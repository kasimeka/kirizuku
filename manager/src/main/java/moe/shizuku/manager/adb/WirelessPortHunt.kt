package moe.shizuku.manager.adb

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.provider.Settings
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.log.PortVerdict
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.start.ClientWifi
import moe.shizuku.manager.start.SettingWrite
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.WirelessDebuggingRequest
import moe.shizuku.manager.start.logged
import moe.shizuku.manager.start.writeGlobal
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.utils.EnvironmentUtils

/** Who turns wireless debugging on while a hunt runs. */
sealed interface WirelessEnabling {
    /** The user's toggle: the hunt follows the setting and gives up when the network is refused. */
    data object Toggle : WirelessEnabling

    /** Loopback: the hotspot and the writes stand in for the toggle, through the framework's reverts. */
    data class Requested(val onHotspotRefused: HotspotRefusal) : WirelessEnabling
}

enum class HotspotRefusal {
    KEEP_SEARCHING,

    /** A locked start: the first refusal is what [WirelessPortHunt.fresh] throws. */
    FAIL,
}

/**
 * Keeps a wireless port findable until [close]: without a network every re-enable can give adbd a new random TLS port,
 * so [fresh] answers the latest, not the first. Lazy: nothing starts before the first [fresh].
 *
 * @param promoteForHotspot the platform only grants the hotspot to a foreground app.
 */
class WirelessPortHunt(
    context: Context,
    private val start: Start,
    private val enabling: WirelessEnabling,
    private val promoteForHotspot: suspend () -> Unit = {},
    private val onForcing: () -> Unit = {},
    private val onWaitingForUnlock: () -> Unit = {},
) {

    /** [failure] ended the hunt for good. */
    private data class State(
        val found: StartTransport.PortCandidate? = null,
        val discovering: Boolean = false,
        val failure: Throwable? = null,
    )

    private val appContext = context.applicationContext
    private val cr = appContext.contentResolver
    private val state = MutableStateFlow(State())

    // A failure ends the hunt rather than reaching the thread's handler, which would crash the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> fail(e) })
    private val startMutex = Mutex()
    private val lock = Any()

    /** How Android took the request to turn wireless debugging on; null before it was asked. */
    private var asked: SettingWrite? = null

    /** What the caller tried already, which may still listen without being adbd's. */
    @Volatile private var excluded = emptySet<Int>()

    @Volatile private var closed = false
    private var mdns: AdbMdns? = null
    private var observer: ContentObserver? = null
    private var unlockReceiver: BroadcastReceiver? = null
    @Volatile private var awaitingAuth = false

    /**
     * The clock runs only while discovery does (not while authorization waits on a lock screen). Throws the hunt's
     * failure.
     */
    suspend fun fresh(exclude: Set<Int>, timeoutMs: Long): StartTransport.PortCandidate? {
        excluded = exclude.toSet()
        if (begin() == null) return null
        while (true) {
            // Unbounded: the hotspot attempt or an unlock may take longer than the window; a failure ends it instead.
            state.first { it.discovering || it.failure != null || usable(it.found, exclude) }
            val reached =
                withTimeoutOrNull(timeoutMs) {
                    state.first { it.failure != null || !it.discovering || usable(it.found, exclude) }
                } ?: return null
            reached.failure?.let { throw it }
            if (usable(reached.found, exclude)) return reached.found
        }
    }

    private fun usable(found: StartTransport.PortCandidate?, exclude: Set<Int>) =
        found != null && found.port !in exclude

    private fun found(port: Int, source: StartTransport.PortSource, verdict: PortVerdict) {
        val valid = Port.of(port) ?: return
        start.ports.add(port, source.logged(), verdict)
        state.update { it.copy(found = StartTransport.PortCandidate(AdbEndpoint.WirelessDebugging(valid), source)) }
    }

    /** Starts the search, once, and tells how Android took the request it makes; null for a closed hunt. */
    internal suspend fun begin(): SettingWrite? = startMutex.withLock {
        when {
            closed -> null
            else -> asked ?: startLocked().also { asked = it }
        }
    }

    private suspend fun startLocked(): SettingWrite {
        // A background worker's request is refused as ERROR_INCOMPATIBLE_MODE.
        if (enabling is WirelessEnabling.Requested) promoteForHotspot()

        val discovery = AdbMdns(appContext, AdbMdns.TLS_CONNECT) { found(it.second, MDNS, ANNOUNCED) }
        val watcher = SettingObserver { onWirelessDebuggingChanged() }
        synchronized(lock) {
            if (closed) return REFUSED
            mdns = discovery
            observer = watcher
        }

        // Without it _adb-tls-connect is never advertised. Best effort.
        val answer = appContext.writeGlobal("adb_wifi_enabled", "1")
        cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, watcher)
        if (closed) {
            val _ = runCatching { cr.unregisterContentObserver(watcher) }
            return answer
        }

        // Discovery waits for the hotspot attempt: NsdManager never queries an interface that appeared later.
        when (enabling) {
            is WirelessEnabling.Requested -> {
                onForcing()
                val onFailFast: ((String) -> Unit)? =
                    when (enabling.onHotspotRefused) {
                        HotspotRefusal.FAIL -> { reason ->
                            fail(IllegalStateException("the local-only hotspot was refused: $reason"))
                        }
                        HotspotRefusal.KEEP_SEARCHING -> null
                    }
                scope.launch {
                    WirelessDebuggingRequest.nudge(
                        appContext,
                        start,
                        onFailFast = onFailFast,
                        onNetworkChanged = { restartDiscovery() },
                    ) {
                        startDiscovery()
                    }
                }
                // Where readable, adbd's property does not depend on NsdManager; refused reads give -1.
                scope.launch { watchTlsProperty() }
            }
            WirelessEnabling.Toggle -> startDiscovery()
        }
        scope.launch { scanWhileNothingIsAnnounced() }
        return answer
    }

    private fun onWirelessDebuggingChanged() {
        when (EnvironmentUtils.wirelessDebuggingState()) {
            // 0 is the framework reverting, which is what Loopback fights; it must not end the attempt.
            OFF ->
                if (awaitingAuth && enabling is WirelessEnabling.Toggle) {
                    fail(SecurityException("Network is not authorized for wireless debugging"))
                } else {
                    handleAuth()
                }
            ON -> startDiscovery()
            // Android 17 QPR3 redacts the setting: not an authorization failure.
            UNKNOWN -> if (enabling is WirelessEnabling.Toggle) startDiscovery()
        }
    }

    private suspend fun watchTlsProperty() {
        var reported = -1
        while (currentCoroutineContext().isActive) {
            val port = runCatching { EnvironmentUtils.getAdbTlsPort() }.getOrDefault(-1)
            if (port > 0 && port != reported && AdbStarter.isPortListening(port)) {
                reported = port
                found(port, TLS_PROPERTY, ANSWERED)
            }
            delay(TLS_PROPERTY_POLL_MS)
        }
    }

    /** For phones that do not announce the port. Less often with time, as each scan knocks on thousands of ports. */
    private suspend fun scanWhileNothingIsAnnounced() {
        var pauseMs = SCAN_PAUSE_MS_MIN
        while (true) {
            delay(pauseMs)
            pauseMs = (pauseMs * 2).coerceAtMost(SCAN_PAUSE_MS_MAX)
            val mayBeOn = EnvironmentUtils.wirelessDebuggingState().mayBeOn
            val known = state.value.found?.port?.takeIf { it !in excluded }
            if (!mayBeOn || (known != null && AdbStarter.isPortListening(known))) continue
            findWirelessPort(exclude = excluded)?.let { found(it, SCAN, ANSWERED) }
        }
    }

    private fun startDiscovery() {
        // close()'s lock, or a search could start after close() checked.
        synchronized(lock) {
            if (closed) return
            val discovery = mdns ?: return
            discovery.start()
            state.update { it.copy(discovering = true) }
        }
    }

    /** A search begun over the other interface may never be queried on this one. */
    private fun restartDiscovery() {
        // close()'s lock, so cleanup cannot run between stop and start.
        synchronized(lock) {
            if (closed) return
            val discovery = mdns ?: return
            discovery.stop()
            discovery.start()
            state.update { it.copy(discovering = true) }
        }
    }

    private fun fail(e: Throwable) = state.update { it.copy(failure = e) }

    private fun handleAuth() {
        // Without Wi-Fi the framework reverts and never asks, locked or not: discovery runs the clock to the fallback.
        if (enabling is WirelessEnabling.Toggle && !ClientWifi.isConnected(appContext)) {
            startDiscovery()
            return
        }
        // Loopback keeps discovering through reverts, and adbd can be up while the setting reads 0. First, as the limit
        // on the question ends when a search begins.
        if (enabling is WirelessEnabling.Toggle) {
            state.update { it.copy(discovering = false) }
            synchronized(lock) { mdns }?.stop()
        }
        // Once: Loopback changes the setting over and over.
        synchronized(lock) {
            if (unlockReceiver != null || closed) return
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) {
                onWaitingForUnlock()
                val askAgain = {
                    val _ = scope.launch {
                        appContext.writeGlobalSetting("adb_wifi_enabled", 1)
                        // A refused write changes nothing, which tells nobody either.
                        if (enabling is WirelessEnabling.Toggle) giveUpOnAuthorization()
                    }
                }
                val receiver =
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (intent.action != Intent.ACTION_USER_PRESENT) return
                            synchronized(lock) {
                                val _ = runCatching { appContext.unregisterReceiver(this) }
                                unlockReceiver = null
                            }
                            askAgain()
                        }
                    }
                unlockReceiver = receiver
                appContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_PRESENT))
            } else if (!awaitingAuth) {
                awaitingAuth = true
                if (enabling is WirelessEnabling.Toggle) scope.launch { giveUpOnAuthorization() }
            }
        }
    }

    /** The framework writes 0 over 0 when its question is refused, which tells nobody. */
    private suspend fun giveUpOnAuthorization() {
        val isAnswered = withTimeoutOrNull(AUTHORIZATION_MS_MAX) { state.first { it.discovering } } != null
        if (!isAnswered) fail(SecurityException("Network is not authorized for wireless debugging"))
    }

    fun close() {
        val toStop: AdbMdns?
        val toUnobserve: ContentObserver?
        val toUnregister: BroadcastReceiver?
        synchronized(lock) {
            if (closed) return
            closed = true
            toStop = mdns
            toUnobserve = observer
            toUnregister = unlockReceiver
            unlockReceiver = null
        }
        val _ = runCatching { toStop?.stop() }
        val _ = toUnobserve?.let { runCatching { cr.unregisterContentObserver(it) } }
        val _ = toUnregister?.let { runCatching { appContext.unregisterReceiver(it) } }
        scope.cancel()
    }

    private companion object {
        const val TLS_PROPERTY_POLL_MS = 1_000L

        /** An announcement comes well within this. */
        const val SCAN_PAUSE_MS_MIN = 5_000L
        const val SCAN_PAUSE_MS_MAX = 40_000L

        /** For the user to answer whether wireless debugging is allowed on this network. */
        const val AUTHORIZATION_MS_MAX = 60_000L
    }
}

private class SettingObserver(private val callback: () -> Unit) : ContentObserver(null) {
    override fun onChange(selfChange: Boolean) = callback()
}
