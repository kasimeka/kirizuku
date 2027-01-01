package moe.shizuku.manager.adb

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.net.ConnectException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Pairing
import moe.shizuku.manager.log.PairingEvent
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.utils.EnvironmentUtils

/**
 * Pairs wireless debugging by reading the code out of the system's "Pair with device" dialog, beating the dialog's
 * short lifetime. On phones it also takes the two taps from Developer options; on TV the user walks there with the
 * remote.
 *
 * It reads only the settings app, both in the service configuration and in the windows it walks: a service that reads
 * whatever is on screen is what scanners rightly warn about.
 */
class AdbPairingAccessibilityService : AccessibilityService() {

    /** Android 17's dialog shows an mDNS hostname with the addresses folded away, so only the code can be read. */
    private data class PairingDialog(val code: String, val host: String?, val port: Int?)

    private val handler = Handler(Looper.getMainLooper())

    private enum class Phase {
        WAITING,
        PAIRING,

        /** The dialog can stay open after a pair, but must not be read again. */
        PAIRED,
    }

    /** Changed by the pairing's own thread too. */
    @Volatile private var phase = Phase.WAITING

    /** So dialog refreshes don't retry the code that failed. */
    private var lastAttempt: String? = null

    private var readsLeft = 0
    private var driveAttempts = 0
    private var driveDone = false

    /** Its page's title also says "Wireless debugging", so the row is not clicked again once opened. */
    private var wirelessOpened = false

    private var lastDriveTarget: String? = null
    private var lastDriveAt = 0L

    private val isTelevision
        get() = EnvironmentUtils.isTelevision() && EnvironmentUtils.isTlsSupported()

    /** Wear OS hides both Settings rows below the fold. */
    private val isWatch
        get() = EnvironmentUtils.isWatch()

    private val dialogHandled
        get() = phase != Phase.WAITING

    override fun onServiceConnected() {
        super.onServiceConnected()

        if (phase == Phase.PAIRED) phase = Phase.WAITING
        driveDone = false
        wirelessOpened = false
        driveAttempts = 0
        lastDriveTarget = null
        instance = this

        Log.event(PairingEvent(if (isTelevision) ACCESSIBILITY_CONNECTED_TV else ACCESSIBILITY_CONNECTED))

        if (isTelevision) {
            // When the app enabled us it has just opened Developer options; bringing the app up would cover it.
            val appEnabledIt = serviceEnabledByApp.getAndSet(false)
            if (!appEnabledIt) {
                val intent =
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                        putExtra(AppConstants.EXTRA_SHOW_PAIRING_DIALOG, true)
                    }
                runCatching { startActivity(intent) }
                    .onFailure { Log.event(PairingEvent(BRING_UP_FAILED, ErrorClass.of(it))) }
            }

            handler.postDelayed(
                {
                    toast(getString(R.string.toast_pairing_timeout))
                    disableSelf()
                },
                TV_TIMEOUT_MS,
            )
            return
        }

        handler.postDelayed(driveAgain, DRIVE_INITIAL_DELAY_MS)
        leaveWhenAbandoned()
    }

    private val leave = Runnable { if (phase != Phase.PAIRING) disableSelf() }

    /** From the last thing the user or the service did here. */
    private fun leaveWhenAbandoned() {
        handler.removeCallbacks(leave)
        val _ = handler.postDelayed(leave, ABANDONED_AFTER_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (dialogHandled || event == null) return
        if (!hostsPairingDialog(event.packageName?.toString())) return

        if (!isTelevision && !driveDone) {
            handler.removeCallbacks(driveAgain)
            handler.postDelayed(driveAgain, DRIVE_EVENT_DELAY_MS)
        }

        // A burst rather than one read: on Android 17 the tap that opens the dialog is its last event, and the code
        // only lands in the window a moment later.
        handler.removeCallbacks(readAgain)
        readsLeft = READ_ATTEMPTS
        readAgain.run()
    }

    private val readAgain = Runnable { readStep() }

    private fun readStep() {
        if (dialogHandled) return

        val dialog = readPairingDialog()
        if (dialog != null) {
            val signature = listOfNotNull(dialog.code, dialog.host, dialog.port?.toString()).joinToString(":")
            if (signature != lastAttempt) {
                lastAttempt = signature
                pair(dialog)
            }
            return
        }

        if (readsLeft-- > 0) handler.postDelayed(readAgain, READ_INTERVAL_MS)
    }

    /** Only ever clicks rows whose text it knows, and stops at the pairing row. */
    private val driveAgain = Runnable { driveStep() }

    private enum class DriveOutcome {
        DONE,
        CONTINUE,
        WAIT,
    }

    private fun driveStep() {
        if (isTelevision || dialogHandled || driveDone) return

        if (readPairingDialog() != null) {
            driveDone = true
            return
        }

        val outcome = settingsRoot()?.let { tapTowardDialog(it) } ?: DriveOutcome.CONTINUE
        when (outcome) {
            DONE -> {
                driveDone = true
                return
            }
            WAIT -> {
                handler.postDelayed(driveAgain, DRIVE_INTERVAL_MS)
                return
            }
            CONTINUE -> Unit
        }

        if (++driveAttempts < DRIVE_ATTEMPTS) {
            handler.postDelayed(driveAgain, DRIVE_INTERVAL_MS)
        } else {
            driveDone = true
            // Tells a Settings that names the rows differently from one the service never saw.
            Log.event(PairingEvent(NO_PAIRING_ROW))
        }
    }

    private fun tapTowardDialog(root: AccessibilityNodeInfo): DriveOutcome {
        if (isAllowNetworkDialog(root)) return WAIT
        val pairRow = findText(root, if (isWatch) PAIR_CODE_TEXTS else setOf(PAIR_CODE_TEXT))?.takeIf(::isActionable)
        return when {
            pairRow != null -> if (clickRow(pairRow, PAIR_CODE_TARGET)) DONE else CONTINUE
            onWirelessDebuggingPage(root) -> {
                stepOnWirelessDebuggingPage(root)
                CONTINUE
            }
            else -> {
                openWirelessDebugging(root)
                CONTINUE
            }
        }
    }

    private fun stepOnWirelessDebuggingPage(root: AccessibilityNodeInfo) {
        val offSwitch = findNode(root, ::isOffSwitch)
        val step =
            wirelessPageStep(
                EnvironmentUtils.wirelessDebuggingState(),
                isPageShown = findTextAnywhere(root, USE_WIRELESS_TEXTS) != null,
                hasOffSwitch = offSwitch != null,
            )
        when (step) {
            TURN_ON -> offSwitch?.let { clickRow(it, WIRELESS_SWITCH_TARGET) }
            SCROLL -> scrollForward(root)
            WAIT -> Unit
        }
    }

    private fun onWirelessDebuggingPage(root: AccessibilityNodeInfo): Boolean =
        wirelessOpened || findTextAnywhere(root, PAIR_CODE_TEXTS + PAIRED_DEVICES_TEXT + USE_WIRELESS_TEXTS) != null

    private fun onDeveloperOptionsPage(root: AccessibilityNodeInfo): Boolean =
        findTextAnywhere(root, DEVELOPER_OPTIONS_TEXTS) != null

    private fun isAllowNetworkDialog(root: AccessibilityNodeInfo): Boolean =
        collectText(listOf(root)).any { text ->
            text.contains("allow wireless debugging", ignoreCase = true) ||
                text.contains("always allow on this network", ignoreCase = true)
        }

    private fun isActionable(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && generateSequence(node) { it.parent }.firstOrNull { it.isClickable }?.isEnabled == true

    private fun isOffSwitch(node: AccessibilityNodeInfo): Boolean =
        node.isCheckable && isUnchecked(node) && node.isVisibleToUser && node.isEnabled

    @Suppress("DEPRECATION")
    private fun isUnchecked(node: AccessibilityNodeInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            node.checked == AccessibilityNodeInfo.CHECKED_STATE_FALSE
        } else {
            !node.isChecked
        }

    /** The title's clickable parent opens the screen; the switch is a sibling, so this does not toggle it. */
    private fun openWirelessDebugging(root: AccessibilityNodeInfo) {
        val wirelessRow = findText(root, setOf(WIRELESS_TEXT))
        if (wirelessRow != null) {
            if (clickRow(wirelessRow, WIRELESS_TARGET)) wirelessOpened = true
        } else if (isWatch || onDeveloperOptionsPage(root)) {
            scrollForward(root)
        }
    }

    private fun settingsRoot(): AccessibilityNodeInfo? =
        runCatching { windows }
            .getOrNull()
            .orEmpty()
            .firstNotNullOfOrNull { window -> window?.root?.takeIf { hostsPairingDialog(it.packageName?.toString()) } }

    /** Depth-first, parent before children. */
    private fun findNode(
        node: AccessibilityNodeInfo,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (matches(node)) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            findNode(child, matches)?.let {
                return it
            }
        }
        return null
    }

    private fun findText(node: AccessibilityNodeInfo, texts: Set<String>) =
        findNode(node) { it.text?.toString() in texts && it.isVisibleToUser }

    /** Also off-screen text: for telling which page is open rather than what to tap. */
    private fun findTextAnywhere(node: AccessibilityNodeInfo, texts: Set<String>) =
        findNode(node) { it.text?.toString() in texts }

    /** Forward only: scrolling back would undo the reveal. */
    private fun scrollForward(root: AccessibilityNodeInfo): Boolean {
        val scrollable = findNode(root) { it.isScrollable } ?: return false
        return runCatching { scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }.getOrDefault(false)
    }

    private fun clickRow(node: AccessibilityNodeInfo, target: String): Boolean {
        val now = System.currentTimeMillis()
        val debounced = target == lastDriveTarget && now - lastDriveAt < CLICK_DEBOUNCE_MS
        val clicked =
            !debounced &&
                runCatching {
                        generateSequence(node) { it.parent }
                            .firstOrNull { it.isClickable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                    }
                    .getOrDefault(false)
        if (clicked) {
            lastDriveTarget = target
            lastDriveAt = now
        }
        return clicked
    }

    /** Reads whole windows: on phones the code and the port sit in sibling views. */
    private fun readPairingDialog(): PairingDialog? {
        val roots =
            runCatching { windows }
                .getOrNull()
                .orEmpty()
                .mapNotNull { window -> window?.root?.takeIf { hostsPairingDialog(it.packageName?.toString()) } }

        // Some skins draw the code in its own popup, so all windows together are tried, but only after each alone.
        val together = if (roots.size > 1) sequenceOf(roots) else emptySequence()
        return (roots.asSequence().map { listOf(it) } + together).firstNotNullOfOrNull {
            parsePairingDialog(collectText(it))
        }
    }

    private fun parsePairingDialog(texts: List<String>): PairingDialog? {
        // The dialog, not the page behind it, which mentions pairing but shows the connect port.
        if (
            texts.none {
                it.contains("pairing code", ignoreCase = true) || it.contains("pair with device", ignoreCase = true)
            }
        )
            return null

        val code = texts.firstNotNullOfOrNull { pairingCode(it) } ?: return null
        val hostPort = texts.asSequence().mapNotNull { HOST_PORT_REGEX.find(it) }.firstOrNull()

        return PairingDialog(
            code = code,
            host = hostPort?.groupValues?.get(1),
            port = hostPort?.groupValues?.get(2)?.toIntOrNull(),
        )
    }

    private suspend fun discoverPairingEndpoint(timeoutMs: Long = PAIRING_DISCOVERY_TIMEOUT_MS): Pair<String, Int>? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                lateinit var mdns: AdbMdns
                mdns =
                    AdbMdns(this@AdbPairingAccessibilityService, AdbMdns.TLS_PAIRING) { (host, port) ->
                        if (port > 0 && continuation.isActive) {
                            mdns.stop()
                            continuation.resume(host to port)
                        }
                    }
                continuation.invokeOnCancellation { mdns.stop() }
                mdns.start()
            }
        }
    }

    private fun collectText(roots: List<AccessibilityNodeInfo>): List<String> = buildList {
        roots.forEach { collectText(it, this) }
    }

    private fun collectText(node: AccessibilityNodeInfo, out: MutableList<String>) {
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        // Some dialogs draw the code and the address as content descriptions.
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }

        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collectText(it, out) }
        }
    }

    /** Skins group the code as `123 456` or `123-456`. */
    private fun pairingCode(text: String): String? =
        CODE_REGEX.find(text)?.value ?: SPACED_CODE_REGEX.find(text)?.let { it.groupValues[1] + it.groupValues[2] }

    // The pairing outlives this service by design: it ends by disabling the service itself.
    @OptIn(DelicateCoroutinesApi::class)
    private fun pair(dialog: PairingDialog) {
        phase = Phase.PAIRING

        GlobalScope.launch(Dispatchers.IO) {
            val record = Pairing(ACCESSIBILITY)
            record.steps.add(DIALOG_READ)
            Log.work(record) { pairFromDialog(dialog, record) }
        }
    }

    private suspend fun pairFromDialog(dialog: PairingDialog, record: Pairing) {
        val endpoint =
            if (dialog.host != null && dialog.port != null) {
                record.steps.add(ADDRESS_FROM_DIALOG)
                dialog.host to dialog.port
            } else {
                discoverPairingEndpoint()?.also { record.steps.add(ADDRESS_DISCOVERED) }
            }
        if (endpoint == null) {
            record.outcome = NO_ENDPOINT
            finish(getString(R.string.cannot_connect_port))
            return
        }
        val (host, port) = endpoint

        val key =
            runCatching { appAdbKey(REPLACE) }
                .getOrElse { e ->
                    record.outcome = KEY_STORE
                    record.error = ErrorClass.of(e.cause ?: e)
                    finish(getString(R.string.adb_error_key_store))
                    return
                }
        record.steps.add(KEY_LOADED)

        AdbPairingClient(host, port, dialog.code, key)
            .use { it.runCatching { start() } }
            .onFailure { e ->
                record.outcome = pairingOutcomeOf(e)
                record.error = ErrorClass.of(e)
                finish(
                    when (e) {
                        is ConnectException -> getString(R.string.cannot_connect_port)
                        is AdbInvalidPairingCodeException -> getString(R.string.paring_code_is_wrong)
                        is AdbKeyException -> getString(R.string.adb_error_key_store)
                        else -> e.localizedMessage ?: e.javaClass.simpleName
                    }
                )
            }
            .onSuccess { success ->
                if (!success) {
                    record.outcome = FAILED
                    finish(getString(R.string.notification_adb_pairing_failed_title))
                    return@onSuccess
                }

                record.outcome = PAIRED
                record.steps.add(PAIRED)
                record.steps.add(START_ASKED)
                onPaired()
            }
    }

    private fun onPaired() {
        val _ = runCatching { startService(AdbPairingService.stopIntent(this)) }

        StartStatusReporter.clear()
        toast(getString(R.string.notification_adb_pairing_succeed_text))
        // Replaces an attempt in flight: it may have been searching since before the phone was paired.
        ShizukuReceiverStarter.start(
            this,
            trigger = PAIRING_ACCESSIBILITY,
            replaceInFlight = true,
        )

        phase = Phase.PAIRED
        // The app switches the service back on when a new pairing is asked for.
        disableSelf()
    }

    private fun finish(message: String) {
        phase = Phase.WAITING
        if (!isTelevision) leaveWhenAbandoned()
        StartStatusReporter.failed(message, PAIRING)
        toast(message)
    }

    // A toast shown as the service disables itself has to outlive it.
    @OptIn(DelicateCoroutinesApi::class)
    private fun toast(message: String) {
        GlobalScope.launch(Dispatchers.Main) {
            Toast.makeText(this@AdbPairingAccessibilityService, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun restartDrive() {
        driveDone = false
        wirelessOpened = false
        driveAttempts = 0
        handler.removeCallbacks(driveAgain)
        handler.postDelayed(driveAgain, DRIVE_INITIAL_DELAY_MS)
        leaveWhenAbandoned()
    }

    private fun hostsPairingDialog(packageName: String?): Boolean =
        packageName?.contains(SETTINGS, ignoreCase = true) == true

    override fun onInterrupt() {
        // Nothing to stop: the service gives no spoken or haptic feedback.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Tells a service switched off (this line) from one whose process died (a crash entry instead).
        Log.event(PairingEvent(if (phase == Phase.PAIRED) ACCESSIBILITY_UNBOUND_PAIRED else ACCESSIBILITY_UNBOUND))
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    companion object {
        /** Android binds a service that is on again after this app's process was ended. */
        internal fun turnOff() {
            instance?.disableSelf()
        }

        private const val TV_TIMEOUT_MS = 3 * 60_000L

        /** Long enough to find the page by hand; left on, it would tap in Settings days later. */
        private const val ABANDONED_AFTER_MS = 10 * 60_000L

        /** Consumed on connect, so it can neither expire during a slow bind nor swallow a later manual re-enable. */
        private val serviceEnabledByApp = AtomicBoolean(false)

        fun noteAppEnabledService() {
            serviceEnabledByApp.set(true)
        }

        fun clearAppEnabledService() {
            serviceEnabledByApp.set(false)
        }

        private const val READ_ATTEMPTS = 15
        private const val READ_INTERVAL_MS = 400L

        private const val WIRELESS_TEXT = "Wireless debugging"
        private const val PAIR_CODE_TEXT = "Pair device with pairing code"

        /** Wear OS calls the row "Pair new device". */
        private val PAIR_CODE_TEXTS = setOf(PAIR_CODE_TEXT, "Pair new device")
        private const val PAIRED_DEVICES_TEXT = "Paired devices"
        private val USE_WIRELESS_TEXTS = setOf("Use wireless debugging")
        private val DEVELOPER_OPTIONS_TEXTS = setOf("Developer options", "USB debugging", "Stay awake")
        private const val WIRELESS_TARGET = "wireless"
        private const val WIRELESS_SWITCH_TARGET = "wireless-switch"
        private const val PAIR_CODE_TARGET = "pairing-code"
        private const val DRIVE_INITIAL_DELAY_MS = 800L
        private const val DRIVE_INTERVAL_MS = 700L
        private const val DRIVE_EVENT_DELAY_MS = 350L
        private const val DRIVE_ATTEMPTS = 20
        private const val CLICK_DEBOUNCE_MS = 1_500L

        @Volatile private var instance: AdbPairingAccessibilityService? = null

        /** An already-enabled service gets no new bind, so tapping Automatic again has to ask it to drive. */
        fun drive() {
            instance?.restartDrive()
        }

        private const val PAIRING_DISCOVERY_TIMEOUT_MS = 8_000L

        /**
         * Matched by word: AOSP uses `com.android.settings`, TVs `com.android.tv.settings`, OEMs still say "settings".
         * Keep in step with the service configuration, which filters events before they reach here.
         */
        private const val SETTINGS = "settings"

        private val CODE_REGEX = Regex("""(?<!\d)\d{6}(?!\d)""")
        private val SPACED_CODE_REGEX = Regex("""(?<!\d)(\d{3})[ -]?(\d{3})(?!\d)""")
        private val HOST_PORT_REGEX = Regex("""(\d{1,3}(?:\.\d{1,3}){3})\s*:\s*(\d{2,5})""")
    }
}
