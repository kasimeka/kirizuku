package moe.shizuku.manager.adb

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.provider.Settings
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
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
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.EnvironmentUtils

/** Who turns wireless debugging on while a hunt runs. */
sealed interface WirelessEnabling {
    /** The user's toggle: the hunt follows the setting and gives up when the network is refused. */
    data object Toggle : WirelessEnabling

    /** Loopback: the hotspot and the writes stand in for the toggle, through the framework's reverts. */
    data class Requested(val onHotspotRefused: HotspotRefusal) : WirelessEnabling
}

/** The hotspot only holds a switch on that Android let this app turn on, and can take away the Wi-Fi the user needs. */
internal fun WirelessEnabling.afterRequest(answer: SettingWrite): WirelessEnabling =
    if (answer == REFUSED) WirelessEnabling.Toggle else this

/** What a change of the switch means to a hunt. */
internal enum class SwitchNews {
    SEARCH,

    /** Android asks whether wireless debugging is allowed on this network, and holds the switch off meanwhile. */
    NETWORK_QUESTION,
    NOTHING;

    companion object {
        /** [isAsking]: a question is open, whose own limit ends it. [isUsers]: nobody here turns the switch on. */
        fun of(switch: DebugSwitchState, isAsking: Boolean, isUsers: Boolean): SwitchNews =
            when (switch) {
                // For Loopback this is the framework reverting, which it fights; it must not end the attempt.
                OFF -> if (isAsking && isUsers) NOTHING else NETWORK_QUESTION
                ON -> SEARCH
                // Android 17 hides the setting: not an authorization failure.
                UNKNOWN -> if (isUsers) SEARCH else NOTHING
            }
    }
}

internal enum class ScanNews {
    SWITCHED,

    /** adbd may have a new one already, and whoever waits for it does not wait long. */
    PORT_IS_DEAD,
}

/** Whether to scan now, and how long to wait after that. */
internal data class ScanPace(val scans: Boolean, val pauseMs: Long) {
    companion object {
        /** [news] is null when [pausedMs] went by without any. */
        fun after(news: ScanNews?, pausedMs: Long): ScanPace =
            when (news) {
                SWITCHED -> ScanPace(scans = false, SCAN_PAUSE_MS_MIN)
                PORT_IS_DEAD -> ScanPace(scans = true, SCAN_PAUSE_MS_MIN)
                null -> ScanPace(scans = true, (pausedMs * 2).coerceAtMost(SCAN_PAUSE_MS_MAX))
            }
    }
}

internal const val SCAN_PAUSE_MS_MIN = 5_000L
private const val SCAN_PAUSE_MS_MAX = 40_000L

/** A switch that changes does not hide that a port is dead; more than these at a time say nothing new. */
private const val SCAN_NEWS_MAX = 8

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
    enabling: WirelessEnabling,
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

    /** The user's from when Android refuses the request. */
    @Volatile private var enabling: WirelessEnabling = enabling

    /** What the caller tried already, which may still listen without being adbd's. */
    @Volatile private var excluded = emptySet<Int>()

    @Volatile private var closed = false
    private var mdns: AdbMdns? = null
    private var observer: ContentObserver? = null
    private var unlockReceiver: BroadcastReceiver? = null
    @Volatile private var awaitingAuth = false

    /** What the scan has not heard of. */
    private val scanNews = Channel<ScanNews>(SCAN_NEWS_MAX, BufferOverflow.DROP_OLDEST)

    /**
     * The clock runs only while discovery does (not while authorization waits on a lock screen). Throws the hunt's
     * failure.
     */
    suspend fun fresh(exclude: Set<Int>, timeoutMs: Long): StartTransport.PortCandidate? {
        val isLastOneDead = !excluded.containsAll(exclude)
        excluded = exclude.toSet()
        if (isLastOneDead) {
            val _ = scanNews.trySend(ScanNews.PORT_IS_DEAD)
        }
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
        val news = HeldNews(::onWirelessDebuggingChanged)
        val watcher = SettingObserver(news::heard)
        synchronized(lock) {
            if (closed) return REFUSED
            mdns = discovery
            observer = watcher
        }
        // Before the write: Android may ask about the network, which turns the switch off again, while that still runs.
        cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, watcher)

        // Without it _adb-tls-connect is never advertised. Best effort.
        val answer = appContext.writeGlobal("adb_wifi_enabled", "1")
        val way = enabling.afterRequest(answer)
        enabling = way
        if (closed) {
            val _ = runCatching { cr.unregisterContentObserver(watcher) }
            return answer
        }

        // Discovery waits for the hotspot attempt: NsdManager never queries an interface that appeared later.
        when (way) {
            is WirelessEnabling.Requested -> {
                onForcing()
                val onFailFast: ((String) -> Unit)? =
                    when (way.onHotspotRefused) {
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
        // For Loopback this is the echo of its own write, and its discovery waits for the hotspot.
        news.release(tellsOfWhatWasHeard = way is WirelessEnabling.Toggle)
        scope.launch { scanWhileNothingIsAnnounced() }
        return answer
    }

    private fun onWirelessDebuggingChanged() {
        val isUsers = enabling is WirelessEnabling.Toggle
        // Loopback changes it over and over itself.
        if (isUsers) {
            val _ = scanNews.trySend(ScanNews.SWITCHED)
        }
        when (SwitchNews.of(EnvironmentUtils.wirelessDebuggingState(), awaitingAuth, isUsers)) {
            SEARCH -> {
                // Off after this is a new question.
                if (isUsers) awaitingAuth = false
                startDiscovery()
            }
            NETWORK_QUESTION -> handleAuth()
            NOTHING -> Unit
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
            val pace = ScanPace.after(withTimeoutOrNull(pauseMs) { scanNews.receive() }, pauseMs)
            pauseMs = pace.pauseMs
            if (!pace.scans) continue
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

        /** For the user to answer whether wireless debugging is allowed on this network. */
        const val AUTHORIZATION_MS_MAX = 60_000L
    }
}

/**
 * Keeps the news of a change until [release]: several say no more than one, as whoever hears it looks for themselves.
 */
internal class HeldNews(private val tell: () -> Unit) {
    private enum class Phase {
        QUIET,
        HEARD,
        OPEN,
    }

    private val phase = AtomicReference(Phase.QUIET)

    fun heard() {
        if (!phase.compareAndSet(Phase.QUIET, Phase.HEARD) && phase.get() == Phase.OPEN) tell()
    }

    fun release(tellsOfWhatWasHeard: Boolean) {
        if (phase.getAndSet(Phase.OPEN) == Phase.HEARD && tellsOfWhatWasHeard) tell()
    }
}

private class SettingObserver(private val callback: () -> Unit) : ContentObserver(null) {
    override fun onChange(selfChange: Boolean) = callback()
}
