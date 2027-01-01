package moe.shizuku.manager.start

import android.content.ContentResolver
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.log.ClientWifiEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HotspotRefusal
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Start

/**
 * Keeps wireless debugging on without Wi-Fi. The framework starts adbd's TLS server when `adb_wifi_enabled` changes,
 * then a second handler stops it for lack of Wi-Fi; writing repeatedly lands writes in that window until one sticks (a
 * platform bug, so best-effort). A local-only hotspot gives mDNS an interface, and goes with the start. See
 * thedjchi/Shizuku issue 165.
 */
object WirelessDebuggingRequest {

    private const val KEY_WIFI_ENABLED = "adb_wifi_enabled"

    /**
     * Measured (issue #79): 80 writes 20 ms apart switch it on reliably; 10 ms or other values sometimes do not. The
     * framework stops adbd ~100 ms after each write; cadence decides whether a check lands late enough.
     */
    private const val INTERVAL_MS = 20L

    /** Minutes: success is catching the framework in a moment it leaves adbd alone. The hotspot stays up throughout. */
    private const val WINDOW_MS = 120_000L
    private const val PASSES_MAX = (WINDOW_MS / INTERVAL_MS).toInt()

    private const val HOTSPOT_TIMEOUT_MS = 12_000L

    /**
     * Refusals are usually a previous reservation still tearing down; a SecurityException ends the attempts at once.
     */
    private const val HOTSPOT_ATTEMPTS = 3
    private const val HOTSPOT_RETRY_DELAY_MS = 1_500L

    /**
     * Where the hotspot displaces Wi-Fi: the poll for Wi-Fi, and the 0->1 bounce once it is there (a same-value write
     * is never passed on).
     */
    private const val WIFI_POLL_MS = 500L
    private const val BOUNCE_MS = 200L

    /** A displaced client drops within a second or two and stays down; a blip must not mark the device. */
    private const val DISPLACEMENT_WATCH_MS = 5_000L
    private const val DISPLACEMENT_CONFIRM_MS = 1_000L
    private const val DISPLACEMENT_POLL_MS = 250L

    /** @param start whose it is: a cancelled start can still be on its way out when the next one has its own. */
    private class HeldHotspot(
        val reservation: WifiManager.LocalOnlyHotspotReservation,
        val start: Start,
        val tookWifiDown: Boolean,
    )

    @Volatile private var held: HeldHotspot? = null

    enum class HotspotFailure {
        NONE,
        INCOMPATIBLE_MODE,
        TETHERING_DISALLOWED,
        OTHER,
    }

    @Volatile private var lastRefusal: String? = null

    @Volatile
    var lastFailure: HotspotFailure = NONE
        private set

    /** Runs until cancelled. The hotspot outlives it: [release] when the start is finished. */
    suspend fun nudge(
        context: Context,
        start: Start,
        /** For a locked start: one hotspot request, and a refusal is handed over with nothing else started. */
        onFailFast: ((String) -> Unit)?,
        /** Wi-Fi connected: a search registered before its interface existed may never send a query. */
        onNetworkChanged: () -> Unit,
        /** Up or not; NsdManager never queries on an interface that appeared after registration. */
        onHotspotSettled: () -> Unit,
    ) =
        withContext(Dispatchers.IO) {
            // The interface first: on some devices it alone keeps wireless debugging on. Not where the hotspot takes
            // the Wi-Fi client down: there the start waits for Wi-Fi, and no-network starts use the persistent port.
            val displaces = ClientWifi.hotspotDisplacesClient(context)
            if (shouldAvoidHotspot(ClientWifi.wantsWifi(context), displaces)) {
                start.hotspot = AVOIDED_IT_DISPLACES_WIFI
                onHotspotSettled()
                awaitWifiAndAsk(context, start, onNetworkChanged)
                return@withContext
            }

            val wifiEnabledBefore = ClientWifi.isEnabled(context)
            val hotspotUp = startHotspot(context, start, if (onFailFast != null) 1 else HOTSPOT_ATTEMPTS)
            if (!hotspotUp && onFailFast != null) {
                onFailFast(lastRefusal ?: "no hotspot")
                return@withContext
            }
            if (hotspotUp && wifiEnabledBefore == true) {
                synchronized(this@WirelessDebuggingRequest) {
                    held = held?.let { HeldHotspot(it.reservation, it.start, tookWifiDown = true) }
                }
            }
            // The platform claims the radio does both; if the client drops anyway, the build is remembered.
            val displaced = AtomicBoolean(false)
            val watch =
                if (hotspotUp && wifiEnabledBefore == true && displaces != true) {
                    launch { if (watchForDisplacement(context)) displaced.set(true) }
                } else {
                    null
                }
            onHotspotSettled()

            val asked = ask(context, start, displaced)
            watch?.cancel()

            if (asked && displaced.get()) {
                ClientWifi.rememberDisplacement()
                // Now: the start goes on to wait for this Wi-Fi.
                release(context, start)
                start.hotspot = GIVEN_UP_IT_DISPLACED_WIFI
                awaitWifiAndAsk(context, start, onNetworkChanged)
            }
        }

    /** False when the setting cannot be written. Reads first: SettingsProvider ignores a same-value write (#79). */
    private suspend fun ask(context: Context, start: Start, displaced: AtomicBoolean): Boolean {
        fun pass(): Boolean {
            start.wirelessPasses++
            if (isEnabled(context.contentResolver)) return true
            start.wirelessWrites++
            return context.putSetting(GLOBAL, KEY_WIFI_ENABLED, "1")
        }

        val deadline = SystemClock.elapsedRealtime() + WINDOW_MS
        val isWanted = { SystemClock.elapsedRealtime() < deadline && !displaced.get() }
        fun noteWritten() {
            start.wirelessPasses++
            start.wirelessWrites++
        }
        val repeated = repeatedCommand("settings put global $KEY_WIFI_ENABLED 1", PASSES_MAX, INTERVAL_MS)
        return writeOverAndOver(
                INTERVAL_MS,
                isWanted,
                ::pass,
                shells =
                    listOf(
                        { repeatThroughServer(repeated, isWanted, ::noteWritten) },
                        { repeatAsRoot(repeated, isWanted, ::noteWritten) },
                    ),
            )
            .also { took -> if (!took) start.wirelessWriteFailed = true }
    }

    /** Without Wi-Fi every write is refused, so here the setting is only bounced each time Wi-Fi connects. */
    private suspend fun awaitWifiAndAsk(
        context: Context,
        start: Start,
        onNetworkChanged: () -> Unit,
    ) {
        val deadline = SystemClock.elapsedRealtime() + WINDOW_MS
        var connected = false
        start.wifiWaitAsks = 0
        while (currentCoroutineContext().isActive && SystemClock.elapsedRealtime() < deadline) {
            val now = ClientWifi.isConnected(context)
            if (now && !connected) {
                start.wifiWaitAsks = (start.wifiWaitAsks ?: 0) + 1
                turnOff(context, start)
                try {
                    delay(BOUNCE_MS)
                } finally {
                    // Cancellation can land in the delay.
                    turnOn(context, start)
                }
                onNetworkChanged()
            }
            connected = now
            delay(WIFI_POLL_MS)
        }
    }

    private suspend fun watchForDisplacement(context: Context): Boolean {
        val start = SystemClock.elapsedRealtime()
        var offSince: Long? = null
        while (true) {
            val now = SystemClock.elapsedRealtime()
            offSince = if (displacementObserved(true, ClientWifi.isEnabled(context))) offSince ?: now else null
            displacementVerdict(now - start, offSince?.let { now - it })?.let {
                return it
            }
            delay(DISPLACEMENT_POLL_MS)
        }
    }

    /** [offFor] is null while the client is on; null result means no answer yet. */
    private fun displacementVerdict(elapsed: Long, offFor: Long?): Boolean? =
        when {
            offFor != null && offFor >= DISPLACEMENT_CONFIRM_MS -> true
            offFor == null && elapsed >= DISPLACEMENT_WATCH_MS -> false
            elapsed >= DISPLACEMENT_WATCH_MS + DISPLACEMENT_CONFIRM_MS -> false
            else -> null
        }

    /** Lets go of the hotspot of [start], if it holds one, and puts back a Wi-Fi client that it took down. */
    fun release(context: Context, start: Start) {
        val hotspot = synchronized(this) { held?.takeIf { it.start === start }?.also { held = null } } ?: return
        close(hotspot.reservation)
        if (hotspot.tookWifiDown) ClientWifi.restoreAfterHotspot(context)
    }

    internal fun close(reservation: WifiManager.LocalOnlyHotspotReservation) {
        runCatching { reservation.close() }.onFailure { Log.event(ClientWifiEvent(HOTSPOT_CLOSE_FAILED)) }
    }

    /** By this app or root: a server that turned it off could end with it, and nobody be left to turn it on again. */
    private fun turnOff(context: Context, start: Start) {
        val written = context.writeSetting(GLOBAL, KEY_WIFI_ENABLED, "0", isKept = null, endsServer = { true })
        if (!written.took) start.wirelessWriteFailed = true
    }

    private fun turnOn(context: Context, start: Start) {
        // Not read back: Android turns it off again within moments, which the writes are there to outlast.
        val written = context.writeSetting(GLOBAL, KEY_WIFI_ENABLED, "1", isKept = null)
        if (!written.took) start.wirelessWriteFailed = true
    }

    private fun isEnabled(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getInt(cr, KEY_WIFI_ENABLED, 0) == 1 }.getOrDefault(false)

    /** An interface for mDNS without touching the user's tethering. The reservation is parked here; it dies with us. */
    private suspend fun startHotspot(context: Context, start: Start, attempts: Int): Boolean {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return when {
            takesOver(start) -> true
            wifi == null -> {
                start.hotspot = NO_WIFI_SERVICE
                false
            }
            else -> requestHotspot(wifi, start, attempts)
        }
    }

    /** Another start's, which is on its way out and may let go of it at the same moment. */
    private fun takesOver(start: Start): Boolean =
        synchronized(this) {
            held = held?.let { HeldHotspot(it.reservation, start, it.tookWifiDown) }
            held != null
        }

    private suspend fun requestHotspot(wifi: WifiManager, start: Start, attempts: Int): Boolean {
        lastRefusal = null
        lastFailure = NONE
        repeat(attempts) { attempt ->
            start.hotspotAttempts++
            val result = attemptHotspot(wifi, start)
            if (result.reservation != null || !result.retryable) return settle(result, start)
            if (attempt < attempts - 1) delay(HOTSPOT_RETRY_DELAY_MS)
        }

        start.hotspot = DID_NOT_COME_UP
        return false
    }

    private fun settle(result: HotspotAttempt, start: Start): Boolean {
        val reservation = result.reservation
        if (reservation != null) {
            synchronized(this) { held = HeldHotspot(reservation, start, tookWifiDown = false) }
        }
        start.hotspot = if (reservation == null) REFUSED else UP
        return reservation != null
    }

    @Suppress("TooGenericExceptionCaught") // Whatever the platform throws at the request ends that attempt.
    private suspend fun attemptHotspot(wifi: WifiManager, start: Start): HotspotAttempt {
        var reason: Int? = null
        var answered = false
        var threw = false
        var retryable = true

        fun refused(e: Exception) {
            threw = true
            start.hotspotRefusal = THREW
            start.hotspotError = ErrorClass.of(e)
            lastRefusal = "${e.javaClass.simpleName}: ${e.message}"
            lastFailure = OTHER
        }

        val started =
            withTimeoutOrNull(HOTSPOT_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        try {
                            wifi.startLocalOnlyHotspot(
                                object : WifiManager.LocalOnlyHotspotCallback() {
                                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                                        answered = true
                                        // When nobody waits for it any more it would stay up until collected.
                                        cont.resume(res) { _, unused, _ -> close(unused) }
                                    }

                                    override fun onStopped() {
                                        answered = true
                                        if (cont.isActive) cont.resume(null)
                                    }

                                    override fun onFailed(failure: Int) {
                                        reason = failure
                                        answered = true
                                        if (cont.isActive) cont.resume(null)
                                    }
                                },
                                Handler(Looper.getMainLooper()),
                            )
                        } catch (e: SecurityException) {
                            retryable = false
                            refused(e)
                        } catch (e: Exception) {
                            refused(e)
                        }
                        if (threw && cont.isActive) cont.resume(null)
                    }
                }
            }

        val refusal = reason
        when {
            refusal != null -> {
                lastFailure =
                    when (refusal) {
                        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> INCOMPATIBLE_MODE
                        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> TETHERING_DISALLOWED
                        else -> OTHER
                    }
                lastRefusal = reasonName(refusal)
                start.hotspotRefusal = refusalOf(refusal)
            }
            // No answer at all means the Wi-Fi stack was not ready, unlike a refusal.
            started == null && !answered && !threw -> {
                lastFailure = OTHER
                lastRefusal = "no answer within ${HOTSPOT_TIMEOUT_MS.milliseconds.inWholeSeconds}s"
                start.hotspotRefusal = NO_ANSWER
            }
        }
        return HotspotAttempt(started, retryable)
    }

    private fun refusalOf(reason: Int): HotspotRefusal =
        when (reason) {
            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> NO_CHANNEL
            WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC -> GENERIC
            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> INCOMPATIBLE_MODE
            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> TETHERING_DISALLOWED
            else -> UNKNOWN
        }

    private class HotspotAttempt(
        val reservation: WifiManager.LocalOnlyHotspotReservation?,
        val retryable: Boolean,
    )

    private fun reasonName(reason: Int): String =
        when (reason) {
            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "no channel available"
            WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC -> "the system refused it"
            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "incompatible mode"
            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "tethering is disallowed"

            else -> "unknown reason $reason"
        }
}
