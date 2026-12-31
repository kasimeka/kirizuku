package moe.shizuku.manager.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Observer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import moe.shizuku.manager.log.AdbEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log

/** With [RESOLVE_RETRY_MS] between them, ten seconds in all: a resolve that nothing answers may never end. */
internal const val RESOLVE_REFUSALS_MAX = 20

private const val RESOLVE_RETRY_MS = 500L

/** Whether a service is looked at again after its [refusals]th refusal, by the `NsdManager` [errorCode] of it. */
internal fun isResolvedAgain(errorCode: Int, refusals: Int): Boolean =
    errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && refusals <= RESOLVE_REFUSALS_MAX

class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val observer: Observer<Pair<String, Int>>,
) {

    @Volatile private var running = false

    @Volatile private var serviceName: String? = null

    // A fresh one for every search: NsdManager refuses a listener it has not finished with, and a
    // search that is stopped and started again straight away has not finished with the last one.
    @Volatile private var listener = newDiscoveryListener()
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)

    /**
     * The service being resolved, and the ones found while it was.
     *
     * NsdManager resolves one service at a time on Android 11 to 13: a second resolve asked for while the first is out
     * is refused, and the service is simply never looked at. A device that advertises more than one adb port - the
     * phone's own, a stale announcement, a second adb instance - would lose every port after the first to a race that
     * looks like discovery finding nothing, so they are queued and resolved one after another.
     */
    @Volatile private var pendingResolve: Found? = null
    private val resolveQueue = ConcurrentLinkedQueue<Found>()
    private val resolveLock = Any()

    /** Runs the queue on after a refusal; nothing else is ever posted to it. */
    private val retries = Handler(Looper.getMainLooper())

    /** A service, and how often NsdManager was too busy to resolve it. */
    private class Found(val info: NsdServiceInfo, val refusals: Int = 0)

    private fun newDiscoveryListener(): DiscoveryListener =
        DiscoveryListener(
            onFound = { onServiceFound(it) },
            onLost = { onServiceLost(it) },
            onRefused = { if (listener === it) running = false },
        )

    // NsdManager documents IllegalArgumentException, and rethrows a system server failure as
    // whatever runtime exception it was: either way discovery is not running.
    @Suppress("TooGenericExceptionCaught")
    fun start() {
        if (running) return
        running = true
        listener = newDiscoveryListener()
        try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            // Discovery that could not be started is not discovery that is running, and a later
            // start() has to be able to try again.
            Log.event(AdbEvent(MDNS_START_FAILED, ErrorClass.of(e)))
            running = false
        }
    }

    // As in start(): a stop the platform refuses leaves nothing for this class to undo.
    @Suppress("TooGenericExceptionCaught")
    fun stop() {
        if (!running) return
        running = false
        // Anything still queued belongs to a search that is over, and resolving it would hand
        // a closed flow a port it can no longer use.
        synchronized(resolveLock) {
            resolveQueue.clear()
            pendingResolve = null
            retries.removeCallbacksAndMessages(null)
        }
        // Asked for whether or not the started callback has arrived yet: discovery can be
        // starting when this is called, and the request to stop it is what ends it either way.
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (e: Exception) {
            Log.event(AdbEvent(MDNS_STOP_FAILED, ErrorClass.of(e)))
        }
    }

    private fun onServiceFound(info: NsdServiceInfo) {
        val found = Found(info)
        synchronized(resolveLock) {
            if (pendingResolve == null) {
                resolve(found)
            } else {
                resolveQueue.add(found)
            }
        }
    }

    /**
     * Resolves [found], and forgets it if the platform refuses so the queue is not stuck behind a service that will
     * never answer.
     *
     * Kept on resolveService on every version: registerServiceInfoCallback, which replaces it, keeps watching the
     * service until it is unregistered, and the queue above is built on one answer per resolve.
     */
    @Suppress("TooGenericExceptionCaught", "DEPRECATION") // as in start()
    private fun resolve(found: Found) {
        pendingResolve = found
        try {
            nsdManager.resolveService(
                found.info,
                ResolveListener(onFailed = { onResolveFailed(found, it) }, onResolved = { onServiceResolved(it) }),
            )
        } catch (e: Exception) {
            Log.event(AdbEvent(MDNS_RESOLVE_FAILED, ErrorClass.of(e)))
            drainResolveQueue()
        }
    }

    /**
     * NsdManager is busy with a resolve from outside this queue: another search's, or one of a search that was stopped.
     * It would refuse every other service too, so the whole queue waits.
     */
    private fun onResolveFailed(found: Found, errorCode: Int) {
        val refusals = found.refusals + 1
        if (!isResolvedAgain(errorCode, refusals)) {
            Log.event(AdbEvent(MDNS_RESOLVE_FAILED))
            drainResolveQueue()
            return
        }
        synchronized(resolveLock) {
            // A refusal of a search that was stopped.
            if (pendingResolve !== found) return
            resolveQueue.add(Found(found.info, refusals))
            val _ = retries.postDelayed(::drainResolveQueue, RESOLVE_RETRY_MS)
        }
    }

    private fun drainResolveQueue() {
        synchronized(resolveLock) {
            pendingResolve = null
            if (!running) {
                resolveQueue.clear()
                return
            }
            val next = resolveQueue.poll() ?: return
            resolve(next)
        }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) observer.onChanged("" to -1)
    }

    private fun onServiceResolved(resolvedService: NsdServiceInfo) {
        val host = resolvedService.hostAddress()?.takeIf(::isLocalAddress)
        if (running && host != null && isPortAvailable(host, resolvedService.port)) {
            serviceName = resolvedService.serviceName
            observer.onChanged(host to resolvedService.port)
        }
        drainResolveQueue()
    }

    private fun NsdServiceInfo.hostAddress(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hostAddresses.firstOrNull()?.hostAddress
        } else {
            @Suppress("DEPRECATION") host?.hostAddress
        }

    private fun isLocalAddress(host: String) =
        NetworkInterface.getNetworkInterfaces().asSequence().any { networkInterface ->
            networkInterface.inetAddresses.asSequence().any { host == it.hostAddress }
        }

    /** Whether something (adbd, by the time this is asked) holds the port: binding it fails when it does. */
    private fun isPortAvailable(host: String, port: Int) =
        try {
            ServerSocket().use {
                it.bind(InetSocketAddress(host, port), 1)
                false
            }
        } catch (_: IOException) {
            true
        }

    private class DiscoveryListener(
        private val onFound: (NsdServiceInfo) -> Unit,
        private val onLost: (NsdServiceInfo) -> Unit,
        private val onRefused: (DiscoveryListener) -> Unit,
    ) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.event(AdbEvent(MDNS_START_FAILED))
            onRefused(this)
        }

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Log.event(AdbEvent(MDNS_STOP_FAILED))

        override fun onServiceFound(serviceInfo: NsdServiceInfo) = onFound(serviceInfo)

        override fun onServiceLost(serviceInfo: NsdServiceInfo) = onLost(serviceInfo)
    }

    private class ResolveListener(
        private val onFailed: (errorCode: Int) -> Unit,
        private val onResolved: (NsdServiceInfo) -> Unit,
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, errorCode: Int) = onFailed(errorCode)

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            onResolved(nsdServiceInfo)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
    }
}
