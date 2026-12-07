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
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.WirelessDebuggingRequest
import moe.shizuku.manager.start.WirelessPortLog
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils

/**
 * Keeps a wireless port findable until [close]: without a network every re-enable can give adbd a new random TLS port,
 * so [fresh] answers the latest, not the first. Lazy: nothing starts before the first [fresh].
 *
 * @param requesting Loopback: the hotspot and the writes stand in for the toggle.
 * @param promoteForHotspot the platform only grants the hotspot to a foreground app.
 * @param failFastOnHotspot a locked start: the first refusal is what [fresh] throws.
 */
class WirelessPortHunt(
    context: Context,
    private val requesting: Boolean,
    private val promoteForHotspot: suspend () -> Unit = {},
    private val onForcing: () -> Unit = {},
    private val onWaitingForUnlock: () -> Unit = {},
    private val failFastOnHotspot: Boolean = false,
) {

    /** [port] is 0 before any; [failure] ended the hunt for good. */
    private data class State(
        val port: Int = 0,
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

    private var started = false

    @Volatile private var closed = false
    private var mdns: AdbMdns? = null
    private var observer: ContentObserver? = null
    private var unlockReceiver: BroadcastReceiver? = null
    @Volatile private var awaitingAuth = false

    /**
     * The clock runs only while discovery does (not while authorization waits on a lock screen). Throws the hunt's
     * failure.
     */
    suspend fun fresh(exclude: Set<Int>, timeoutMs: Long): Int? {
        if (closed) return null
        ensureStarted()
        while (true) {
            // Unbounded: the hotspot attempt or an unlock may take longer than the window; a failure ends it instead.
            state.first { it.discovering || it.failure != null || usable(it.port, exclude) }
            val reached =
                withTimeoutOrNull(timeoutMs) {
                    state.first { it.failure != null || !it.discovering || usable(it.port, exclude) }
                } ?: return null
            reached.failure?.let { throw it }
            if (usable(reached.port, exclude)) return reached.port
        }
    }

    private fun usable(port: Int, exclude: Set<Int>) = port > 0 && port !in exclude

    private suspend fun ensureStarted() {
        startMutex.withLock {
            if (started || closed) return
            started = true
            startLocked()
        }
    }

    private suspend fun startLocked() {
        // A background worker's request is refused as ERROR_INCOMPATIBLE_MODE.
        if (requesting) promoteForHotspot()

        val discovery =
            AdbMdns(appContext, AdbMdns.TLS_CONNECT) { p ->
                if (p.second > 0) {
                    WirelessPortLog.resolved(p.second, StartTransport.PortSource.MDNS)
                    state.update { it.copy(port = p.second) }
                }
            }
        val watcher = SettingObserver { onWirelessDebuggingChanged() }
        synchronized(lock) {
            if (closed) return
            mdns = discovery
            observer = watcher
        }

        // Without it _adb-tls-connect is never advertised. Best effort.
        appContext.writeGlobalSetting("adb_wifi_enabled", 1)
        cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, watcher)
        if (closed) {
            runCatching { cr.unregisterContentObserver(watcher) }
            return
        }

        // Discovery waits for the hotspot attempt: NsdManager never queries an interface that appeared later.
        if (requesting) {
            onForcing()
            scope.launch {
                WirelessDebuggingRequest.nudge(
                    appContext,
                    { message -> Diag.info(AppConstants.TAG, "Requesting wireless debugging: $message") },
                    onFailFast =
                        if (failFastOnHotspot) {
                            { reason ->
                                Diag.warn(AppConstants.TAG, "Forced wireless debugging gave up: $reason")
                                fail(IllegalStateException("the local-only hotspot was refused: $reason"))
                            }
                        } else {
                            null
                        },
                    onNetworkChanged = { restartDiscovery() },
                ) {
                    startDiscovery()
                }
            }
            // Where readable, adbd's property does not depend on NsdManager; refused reads give -1.
            scope.launch { watchTlsProperty() }
        } else {
            startDiscovery()
        }
    }

    private fun onWirelessDebuggingChanged() {
        when (EnvironmentUtils.wirelessDebuggingState()) {
            // 0 is the framework reverting, which is what Loopback fights; it must not end the attempt.
            DebugSwitchState.OFF ->
                if (awaitingAuth && !requesting) {
                    fail(SecurityException("Network is not authorized for wireless debugging"))
                } else {
                    handleAuth()
                }
            DebugSwitchState.ON -> startDiscovery()
            // Android 17 QPR3 redacts the setting: not an authorization failure.
            DebugSwitchState.UNKNOWN -> if (!requesting) startDiscovery()
        }
    }

    private suspend fun watchTlsProperty() {
        var reported = -1
        while (currentCoroutineContext().isActive) {
            val port = runCatching { EnvironmentUtils.getAdbTlsPort() }.getOrDefault(-1)
            if (port > 0 && port != reported && AdbStarter.isPortListening(port)) {
                reported = port
                WirelessPortLog.resolved(port, StartTransport.PortSource.TLS_PROPERTY)
                state.update { it.copy(port = port) }
            }
            delay(TLS_PROPERTY_POLL_MS)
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
        // Once: Loopback changes the setting over and over.
        synchronized(lock) {
            if (unlockReceiver != null || closed) return
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) {
                onWaitingForUnlock()
                val receiver =
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (intent.action != Intent.ACTION_USER_PRESENT) return
                            synchronized(lock) {
                                runCatching { appContext.unregisterReceiver(this) }
                                unlockReceiver = null
                            }
                            appContext.writeGlobalSetting("adb_wifi_enabled", 1)
                        }
                    }
                unlockReceiver = receiver
                appContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_PRESENT))
            } else {
                awaitingAuth = true
            }
        }

        // Loopback keeps discovering through reverts, and adbd can be up while the setting reads 0.
        if (!requesting) {
            state.update { it.copy(discovering = false) }
            synchronized(lock) { mdns }?.stop()
        }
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
        runCatching { toStop?.stop() }
        toUnobserve?.let { runCatching { cr.unregisterContentObserver(it) } }
        toUnregister?.let { runCatching { appContext.unregisterReceiver(it) } }
        scope.cancel()
    }

    private companion object {
        const val TLS_PROPERTY_POLL_MS = 1_000L
    }
}

private class SettingObserver(private val callback: () -> Unit) : ContentObserver(null) {
    override fun onChange(selfChange: Boolean) = callback()
}
