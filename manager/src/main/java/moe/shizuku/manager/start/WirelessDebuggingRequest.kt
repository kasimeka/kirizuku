package moe.shizuku.manager.start

import android.content.ContentResolver
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.utils.Diag

/**
 * Keeps wireless debugging on without Wi-Fi. The framework starts adbd's TLS server when `adb_wifi_enabled` changes,
 * then a second handler stops it for lack of Wi-Fi; writing repeatedly lands writes in that window until one sticks (a
 * platform bug, so best-effort). A local-only hotspot gives mDNS an interface, and goes with the start. See
 * thedjchi/Shizuku issue 165.
 */
object WirelessDebuggingRequest {

    private const val KEY_WIFI_ENABLED = "adb_wifi_enabled"

    /** Measured (issue #79): 80 writes 20 ms apart switch it on reliably; 10 ms or other values sometimes do not. */
    private const val BURST_COUNT = 80
    private const val BURST_INTERVAL_MS = 20L

    /** The framework stops adbd ~100 ms after each write; cadence decides whether a check lands late enough. */
    private const val INTERVAL_MS = 20L

    /** Minutes: success is catching the framework in a moment it leaves adbd alone. The hotspot stays up throughout. */
    private const val WINDOW_MS = 120_000L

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

    @Volatile private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    enum class HotspotFailure {
        NONE,
        INCOMPATIBLE_MODE,
        TETHERING_DISALLOWED,
        OTHER,
    }

    @Volatile private var lastRefusal: String? = null

    @Volatile
    var lastFailure: HotspotFailure = HotspotFailure.NONE
        private set

    @Volatile private var clientWifiWasOn = false

    /** Runs until cancelled. The hotspot outlives it: [releaseHotspot] when the start is finished. */
    suspend fun nudge(
        context: Context,
        log: (String) -> Unit,
        /** For a locked start: one hotspot request, and a refusal is handed over with nothing else started. */
        onFailFast: ((String) -> Unit)?,
        /** Wi-Fi connected: a search registered before its interface existed may never send a query. */
        onNetworkChanged: () -> Unit,
        /** Up or not; NsdManager never queries on an interface that appeared after registration. */
        onHotspotSettled: () -> Unit,
    ) =
        withContext(Dispatchers.IO) {
            val cr = context.contentResolver

            // The interface first: on some devices it alone keeps wireless debugging on. Not where the hotspot takes
            // the Wi-Fi client down: there the start waits for Wi-Fi, and no-network starts use the persistent port.
            val displaces = ClientWifi.hotspotDisplacesClient(context)
            if (shouldAvoidHotspot(ClientWifi.wantsWifi(context), displaces)) {
                log(
                    "this device cannot hold a hotspot next to Wi-Fi and Wi-Fi is on: waiting for Wi-Fi instead of raising a hotspot"
                )
                onHotspotSettled()
                awaitWifiAndAsk(context, cr, log, onNetworkChanged)
                return@withContext
            }

            val wifiEnabledBefore = ClientWifi.isEnabled(context)
            val hotspotUp = startHotspot(context, log, if (onFailFast != null) 1 else HOTSPOT_ATTEMPTS)
            if (!hotspotUp && onFailFast != null) {
                onFailFast(lastRefusal ?: "no hotspot")
                return@withContext
            }
            if (hotspotUp && wifiEnabledBefore == true) clientWifiWasOn = true
            // The platform claims the radio does both; if the client drops anyway, the build is remembered.
            val displaced = AtomicBoolean(false)
            val watch =
                if (hotspotUp && wifiEnabledBefore == true && displaces != true) {
                    launch { if (watchForDisplacement(context)) displaced.set(true) }
                } else {
                    null
                }
            onHotspotSettled()

            val asked = ask(cr, log, displaced)
            watch?.cancel()

            when {
                asked == null -> Unit
                displaced.get() -> {
                    ClientWifi.rememberDisplacement()
                    releaseHotspot()
                    // Now: the start goes on to wait for this Wi-Fi.
                    restoreClientWifi(context)
                    log(
                        "the hotspot switched Wi-Fi off although the platform says the radio can do both: giving it up and waiting for Wi-Fi (remembered for this build)"
                    )
                    awaitWifiAndAsk(context, cr, log, onNetworkChanged)
                }
                else ->
                    Diag.info(
                        AppConstants.TAG,
                        "Requesting wireless debugging: asked ${asked.writes} times over ${asked.passes} passes, " +
                            "hotspot ${if (reservation == null) "not running" else "running"}",
                    )
            }
        }

    private class Asked(val passes: Int, val writes: Int)

    /** Null when the setting cannot be written. Reads first: SettingsProvider ignores a same-value write (#79). */
    private suspend fun ask(cr: ContentResolver, log: (String) -> Unit, displaced: AtomicBoolean): Asked? {
        var passes = 0
        var writes = 0

        fun pass(): Boolean {
            passes++
            if (isEnabled(cr)) return true
            writes++
            return writeOnce(cr)
        }

        if (!pass()) {
            log("the wireless debugging setting could not be written")
            return null
        }
        log(if (writes == 0) "wireless debugging is already on" else "asking for wireless debugging")

        val deadline = System.currentTimeMillis() + WINDOW_MS
        var burst = 1
        while (burst < BURST_COUNT && !displaced.get()) {
            currentCoroutineContext().ensureActive()
            pass()
            delay(BURST_INTERVAL_MS)
            burst++
        }
        while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline && !displaced.get()) {
            pass()
            delay(INTERVAL_MS)
        }
        return Asked(passes, writes)
    }

    /** Without Wi-Fi every write is refused, so here the setting is only bounced each time Wi-Fi connects. */
    private suspend fun awaitWifiAndAsk(
        context: Context,
        cr: ContentResolver,
        log: (String) -> Unit,
        onNetworkChanged: () -> Unit,
    ) {
        val deadline = System.currentTimeMillis() + WINDOW_MS
        var connected = false
        var asked = 0
        while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
            val now = ClientWifi.isConnected(context)
            if (now && !connected) {
                asked++
                log("Wi-Fi is connected: asking for wireless debugging over it")
                writeValue(cr, 0)
                try {
                    delay(BOUNCE_MS)
                } finally {
                    // Cancellation can land in the delay.
                    writeValue(cr, 1)
                }
                onNetworkChanged()
            }
            connected = now
            delay(WIFI_POLL_MS)
        }
        Diag.info(
            AppConstants.TAG,
            "Requesting wireless debugging: waited for Wi-Fi without a hotspot, asked $asked times",
        )
    }

    private suspend fun watchForDisplacement(context: Context): Boolean {
        val start = System.currentTimeMillis()
        var offSince: Long? = null
        while (true) {
            val now = System.currentTimeMillis()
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

    fun releaseHotspot() {
        runCatching { reservation?.close() }
            .onFailure { Diag.warn(AppConstants.TAG, "Could not close the local-only hotspot", it) }
        reservation = null
    }

    /** After [releaseHotspot]: puts back a Wi-Fi client the hotspot took down. */
    fun restoreClientWifi(context: Context) {
        if (!clientWifiWasOn) return
        clientWifiWasOn = false
        ClientWifi.restoreAfterHotspot(context)
    }

    private fun writeOnce(cr: ContentResolver): Boolean = writeValue(cr, 1)

    private fun writeValue(cr: ContentResolver, value: Int): Boolean =
        runCatching { Settings.Global.putInt(cr, KEY_WIFI_ENABLED, value) }
            .onFailure { Diag.warn(AppConstants.TAG, "Could not ask for wireless debugging", it) }
            .isSuccess

    private fun isEnabled(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getInt(cr, KEY_WIFI_ENABLED, 0) == 1 }.getOrDefault(false)

    /** An interface for mDNS without touching the user's tethering. The reservation is parked here; it dies with us. */
    private suspend fun startHotspot(context: Context, log: (String) -> Unit, attempts: Int): Boolean {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return when {
            reservation != null -> true
            wifi == null -> {
                log("no Wi-Fi service to bring a hotspot up with")
                false
            }
            else -> requestHotspot(wifi, log, attempts)
        }
    }

    private suspend fun requestHotspot(wifi: WifiManager, log: (String) -> Unit, attempts: Int): Boolean {
        lastRefusal = null
        lastFailure = HotspotFailure.NONE
        for (attempt in 0 until attempts) {
            val result = attemptHotspot(wifi, attempt, attempts)
            if (result.reservation != null || !result.retryable) return settle(result, log)
            if (attempt < attempts - 1) delay(HOTSPOT_RETRY_DELAY_MS)
        }

        log("the local-only hotspot did not come up")
        return false
    }

    private fun settle(result: HotspotAttempt, log: (String) -> Unit): Boolean {
        val held = result.reservation
        if (held == null) {
            log("the local-only hotspot was refused; not asking again")
        } else {
            reservation = held
            log("local-only hotspot is up")
        }
        return held != null
    }

    @Suppress("TooGenericExceptionCaught") // Whatever the platform throws at the request ends that attempt.
    private suspend fun attemptHotspot(
        wifi: WifiManager,
        attempt: Int,
        attempts: Int,
    ): HotspotAttempt {
        var reason: Int? = null
        var answered = false
        var threw = false
        var retryable = true

        fun refused(e: Exception) {
            threw = true
            Diag.warn(AppConstants.TAG, "Could not start a local-only hotspot", e)
            lastRefusal = "${e.javaClass.simpleName}: ${e.message}"
            lastFailure = HotspotFailure.OTHER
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
                                        if (cont.isActive) cont.resume(res)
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

        when {
            reason != null -> {
                lastFailure =
                    when (reason) {
                        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> HotspotFailure.INCOMPATIBLE_MODE
                        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED ->
                            HotspotFailure.TETHERING_DISALLOWED
                        else -> HotspotFailure.OTHER
                    }
                Diag.warn(
                    AppConstants.TAG,
                    "Local-only hotspot refused (attempt ${attempt + 1} of $attempts): " +
                        reasonName(reason!!).also { lastRefusal = it },
                )
            }
            // No answer at all means the Wi-Fi stack was not ready, unlike a refusal.
            started == null && !answered && !threw -> {
                lastFailure = HotspotFailure.OTHER
                Diag.warn(
                        AppConstants.TAG,
                        "Local-only hotspot did not answer within ${HOTSPOT_TIMEOUT_MS.milliseconds.inWholeSeconds}s " +
                            "(attempt ${attempt + 1} of $attempts)",
                    )
                    .also { lastRefusal = "no answer within ${HOTSPOT_TIMEOUT_MS.milliseconds.inWholeSeconds}s" }
            }
        }
        return HotspotAttempt(started, retryable)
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
