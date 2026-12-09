package moe.shizuku.manager.manage

import android.content.ContentResolver
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.edit
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.HidingEnd
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.HidingInterval
import moe.shizuku.manager.log.HidingSignal
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Opened
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.start.AdbEnvironment
import moe.shizuku.manager.start.liveAdbEnvironment
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.shizuku.Shizuku

/** One setting a restrictive app reads, and [hidden], the value it should see instead. */
data class SettingKey(
    val namespace: String,
    val name: String,
    val hidden: String,
    /**
     * Written back when nothing was recorded; null where only the user's own value will do (service list, DNS host).
     */
    val visible: String? = null,
) {
    val id: String
        get() = "$namespace/$name"
}

/**
 * What restrictive apps check. Without root a setting cannot be answered per caller, so hiding really changes it for
 * the whole device, and only for as long as the listed app is in front.
 */
enum class Signal(
    @param:StringRes val labelRes: Int,
    val keys: List<SettingKey>,
) {
    DEVELOPER_OPTIONS(
        R.string.developer_options,
        listOf(SettingKey("global", "development_settings_enabled", "0", visible = "1")),
    ),
    USB_DEBUGGING(
        R.string.usb_debugging,
        listOf(SettingKey("global", "adb_enabled", "0", visible = "1")),
    ),
    WIRELESS_DEBUGGING(
        R.string.wireless_debugging,
        listOf(SettingKey("global", "adb_wifi_enabled", "0", visible = "1")),
    ),
    ACCESSIBILITY(
        R.string.accessibility_services,
        // The list first both ways: the switch on with an empty list is turned back off by the platform, for good.
        listOf(
            SettingKey("secure", "enabled_accessibility_services", ""),
            SettingKey("secure", "accessibility_enabled", "0", visible = "1"),
        ),
    ),

    /** The hostname too: an app reading settings would still find it with the mode off. */
    PRIVATE_DNS(
        R.string.hiding_signal_private_dns,
        listOf(
            SettingKey("global", "private_dns_mode", "off"),
            SettingKey("global", "private_dns_specifier", ""),
        ),
    ),

    /** Not a setting: hidden by stopping the VPN client, so the device's tunnel really goes down. */
    VPN(
        R.string.hiding_signal_vpn,
        emptyList(),
    ),
}

/**
 * Lists are a rule, not a state: [reconcile] hides the signals naming the app in front and puts back the rest. Every
 * write is read back, and originals are restored exactly (a never-set key is deleted, not emptied).
 */
object Hiding {

    private const val PREF_PREFIX_ORIGINALS = "hiding_originals_"
    private const val PREF_HIDDEN_KEYS = "hiding_hidden_keys"
    private const val PREF_HIDDEN_SINCE = "hiding_since"

    const val ACTION_RESTORE_HIDING = "moe.shizuku.manager.action.RESTORE_HIDING"
    const val ACTION_RESUME_HIDING = "moe.shizuku.manager.action.RESUME_HIDING"

    private fun originalsPref(signal: Signal) = "$PREF_PREFIX_ORIGINALS${signal.name}"

    /**
     * Null when never set, unlike empty (an emptied accessibility list); the shell's `settings get` can't tell them
     * apart.
     */
    private fun readKey(key: SettingKey): String? =
        runCatching { resolver.getString(key.namespace, key.name) }.getOrNull()

    /**
     * Direct, with WRITE_SECURE_SETTINGS: through Shizuku, hiding the debugging switch would kill the server restoring
     * it.
     */
    private val resolver: ContentResolver
        get() = ShizukuApplication.application.contentResolver

    private fun ContentResolver.getString(namespace: String, name: String): String? =
        when (namespace) {
            "global" -> Settings.Global.getString(this, name)
            "secure" -> Settings.Secure.getString(this, name)
            else -> null
        }

    /** Checked before every pass: without the shell nobody can say which app is in front. */
    fun shellAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Android 17 redacts the debugging switches to 0, so for those the remembered write ([markHidden]) answers. */
    fun isHidden(signal: Signal): Boolean =
        when (signal) {
            Signal.VPN -> HidingVpn.vpnTakenDown()
            else ->
                signal.keys.all { key ->
                    if (isRedacted(key)) key.id in hiddenKeys() else readKey(key) == key.hidden
                }
        }

    private fun isRedacted(key: SettingKey): Boolean =
        key.namespace == "global" && EnvironmentUtils.isDebugSwitchReadRedacted(key.name)

    private fun hiddenKeys(): Set<String> =
        ShizukuSettings.getPreferences().getStringSet(PREF_HIDDEN_KEYS, emptySet()).orEmpty().toSet()

    private fun markHidden(key: SettingKey, hidden: Boolean) {
        val keys = if (hidden) hiddenKeys() + key.id else hiddenKeys() - key.id
        ShizukuSettings.getPreferences().edit { putStringSet(PREF_HIDDEN_KEYS, keys) }
    }

    /** 0 when nothing is hidden. */
    private fun hiddenSince(): Long = ShizukuSettings.getPreferences().getLong(PREF_HIDDEN_SINCE, 0L)

    private fun forgetHiddenSince() {
        ShizukuSettings.getPreferences().edit { remove(PREF_HIDDEN_SINCE) }
    }

    /** Derived from the foreground each pass rather than tracked, so a process killed mid-hide recovers next pass. */
    fun reconcile(): String? {
        val foreground = HidingForeground.foregroundPackage()

        // An app we just launched counts as in front until it is: by then it may already have read the settings.
        val opening = HidingOpening.settle(foreground, HidingForeground.foregroundResumedAt)

        HidingCloses.forgetCloseOnceReopened(foreground)

        // A system overlay such as BiometricPrompt leaves no foreground; the hide holds until another app resumes.
        val candidate = foreground ?: lastHidingFor
        val inFront =
            opening
                ?: candidate?.takeIf {
                    !HidingCloses.closedByUserSince(it, hiddenSince()) && HidingCloses.mayActFor(it)
                }

        val held = Signal.entries.map { applyRule(it, inFront) }
        val hidingFor = if (held.any { it }) inFront else null

        noteHideEnded(hidingFor)
        lastHidingFor = hidingFor

        if (hidingFor == null) {
            forgetHiddenSince()
            HidingCloses.managerStops.clear()
        }
        return hidingFor
    }

    /** Whether [signal] is hidden for [inFront] afterwards. */
    private fun applyRule(signal: Signal, inFront: String?): Boolean {
        val apps = HidingLists.appsFor(signal)
        return when {
            !HidingLists.isSignalEnabled(signal) -> {
                putBack(signal)
                false
            }
            apps.isEmpty() -> false
            // Never cut the connection the watch works through, whatever a list says.
            carriesSession(signal) -> {
                putBack(signal)
                false
            }
            inFront != null && inFront in apps -> {
                if (!isHidden(signal)) hide(signal, inFront)
                isHidden(signal)
            }
            else -> {
                putBack(signal)
                false
            }
        }
    }

    /**
     * The hidden window cannot be watched over adb, so the interval's record is the only account of why a hide ended.
     */
    private fun noteHideEnded(hidingFor: String?) {
        val wasHidingFor = lastHidingFor
        if (wasHidingFor == null || hidingFor != null) return

        val closedAt = HidingCloses.recordClose(wasHidingFor, hiddenSince())
        endInterval(if (closedAt != null) HidingEnd.CLOSED_BY_USER else HidingEnd.LEFT)
    }

    private var lastHidingFor: String? = null

    /** The interval being hidden for, written once when it ends. */
    private var interval: Opened<HidingInterval>? = null

    /** The interval for [app], begun at its first hide; one for another app ends first. */
    @Synchronized
    private fun intervalFor(app: String): HidingInterval {
        val open = interval
        if (open != null && open.record.app.value == app) return open.record
        if (open != null) endInterval(HidingEnd.OTHER_APP_LISTED)
        return Log.open(HidingInterval(PackageName(app))).also { interval = it }.record
    }

    @Synchronized
    private fun endInterval(end: HidingEnd) {
        val open = interval ?: return
        interval = null
        open.record.end = end
        open.end()
    }

    /** Puts back what an interval hid, or what one left behind when the process died during it. */
    @Synchronized
    private fun noteRestore(signal: Signal, restored: Boolean) {
        val open = interval
        val logged = signal.logged()
        when {
            open != null && restored -> open.record.restored.add(logged)
            open != null -> open.record.restoreFailed.add(logged)
            restored -> Log.event(HidingEvent(HidingWhat.LEFTOVER_RESTORED, signal = logged))
            else -> Log.event(HidingEvent(HidingWhat.LEFTOVER_RESTORE_FAILED, signal = logged))
        }
    }

    @Synchronized
    private fun noteSkippedRestore(signal: Signal) {
        interval?.record?.restoreSkipped?.add(signal.logged())
    }

    /** The server is a child of adbd, so switching off its transport kills it mid-hide, and the watchdog loops. */
    private fun stopsShizuku(event: AdbEnvironment.Event): Boolean =
        AdbEnvironment.Loss.ShizukuStops in ShizukuApplication.application.liveAdbEnvironment().lossesFrom(event)

    fun carriesSession(signal: Signal): Boolean =
        !HidingForeground.hasUsageAccess() &&
            when (signal) {
                // adbd runs while either switch is on: one carries the server when it is the only one on.
                Signal.WIRELESS_DEBUGGING -> stopsShizuku(AdbEnvironment.Event.WirelessDebugging(on = false))

                Signal.USB_DEBUGGING -> stopsShizuku(AdbEnvironment.Event.UsbDebugging(on = false))

                else -> false
            }

    fun isListed(packageName: String): Boolean =
        Signal.entries.any { signal ->
            HidingLists.isSignalEnabled(signal) && packageName in HidingLists.appsFor(signal) && !carriesSession(signal)
        }

    fun activeListedPackages(): Set<String> = buildSet {
        Signal.entries.forEach { signal ->
            if (HidingLists.isSignalEnabled(signal) && !carriesSession(signal)) {
                addAll(HidingLists.appsFor(signal))
            }
        }
    }

    fun isAccessibilityHiddenFor(packageName: String): Boolean =
        HidingLists.isSignalEnabled(Signal.ACCESSIBILITY) &&
            packageName in HidingLists.appsFor(Signal.ACCESSIBILITY) &&
            isHidden(Signal.ACCESSIBILITY)

    /**
     * Stops [HidingOpening.restartForLaunch] made this hiding interval, per app: an unmatched stop's exit record reads
     * as the user closing the app, and the settings come back while it is open.
     */
    internal class ManagerStops {
        private val stops = HashMap<String, MutableList<Long>>()

        @Synchronized
        fun record(packageName: String, at: Long) {
            stops.getOrPut(packageName) { mutableListOf() }.add(at)
        }

        /** Each stop accounts for at most one exit, the closest within the slack: a stop leaves exactly one record. */
        @Synchronized
        fun userExits(packageName: String, exits: List<Long>): List<Long> {
            val unmatched = exits.toMutableList()
            stops[packageName].orEmpty().sorted().forEach { stop ->
                unmatched
                    .filter { kotlin.math.abs(it - stop) <= LOOPBACK_STOP_SLACK_MS }
                    .minByOrNull { kotlin.math.abs(it - stop) }
                    ?.let { unmatched.remove(it) }
            }
            return unmatched
        }

        /** Matched before the time filter: a restart's exit comes before the hide began. */
        @Synchronized
        fun latestUserExit(packageName: String, exits: List<Long>, sinceMillis: Long): Long? =
            userExits(packageName, exits).filter { it >= sinceMillis }.maxOrNull()

        @Synchronized
        fun forget(packageName: String, at: Long) {
            stops[packageName]?.remove(at)
        }

        @Synchronized fun clear() = stops.clear()
    }

    private const val LOOPBACK_STOP_SLACK_MS = 3_000L

    /** Originals are recorded before the first write and never overwritten, so a second hide cannot record the lie. */
    internal fun hide(signal: Signal, app: String): Boolean {
        val record = intervalFor(app)
        val hidden = hideSignal(signal)
        if (hidden) record.hidden.add(signal.logged()) else record.hideFailed.add(signal.logged())
        return hidden
    }

    private fun hideSignal(signal: Signal): Boolean {
        if (signal == Signal.VPN) return HidingVpn.takeVpnDown()
        if (isHidden(signal)) return true

        // Exit records are compared against this.
        if (hiddenSince() == 0L) {
            ShizukuSettings.getPreferences().edit { putLong(PREF_HIDDEN_SINCE, System.currentTimeMillis()) }
        }

        val saved = originals(signal)
        signal.keys
            // A redacted zero is not what the switch was; restoring it would leave the switch off.
            .filter { key -> !isRedacted(key) && !saved.containsKey(key.id) }
            .forEach { key ->
                val current = readKey(key)
                if (trustworthy(key, current)) saved[key.id] = current
            }
        writeOriginals(signal, saved)

        val written =
            signal.keys.map { key ->
                val wrote = writeKey(key, key.hidden)
                if (wrote && isRedacted(key)) markHidden(key, true)
                wrote
            }
        return written.all { it }
    }

    /** A key that will not go back keeps its recorded value, so the restore is tried again. */
    private fun restore(signal: Signal): Boolean {
        if (signal == Signal.VPN) return HidingVpn.bringVpnBack().also { noteRestore(signal, it) }

        val saved = originals(signal)
        val restored = signal.keys.map { restoreKey(it, saved) }
        writeOriginals(signal, saved)
        return restored.all { it }.also { noteRestore(signal, it) }
    }

    private fun restoreKey(key: SettingKey, saved: MutableMap<String, String?>): Boolean {
        if (!saved.containsKey(key.id)) return bringRedactedBack(key)

        val value = saved.remove(key.id)
        val restored = writeBack(key, value)
        if (!restored) saved[key.id] = value
        return restored
    }

    /** Redacted keys are never recorded, so the marker is the only sign they were hidden. */
    private fun bringRedactedBack(key: SettingKey): Boolean {
        if (!isRedacted(key) || key.id !in hiddenKeys()) return true

        val visible = key.visible
        val written = visible != null && writeKey(key, visible)
        if (written) markHidden(key, false)
        return written
    }

    /** False only when a write would not take. A redacted key gets [SettingKey.visible], never a stored zero. */
    private fun writeBack(key: SettingKey, value: String?): Boolean {
        if (isRedacted(key) && key.visible == null) return true
        if (!isRedacted(key) && !trustworthy(key, value)) {
            Signal.entries.firstOrNull { key in it.keys }?.let(::noteSkippedRestore)
            return true
        }

        val restoreTo = if (isRedacted(key)) key.visible else value
        val written = writeKey(key, restoreTo)
        if (written) markHidden(key, false)
        return written
    }

    /** Puts back everything hidden, and ends the interval hidden for with [end]. */
    fun restoreAll(end: HidingEnd): Boolean =
        Signal.entries
            .filter(::hasRecord)
            .fold(true) { all, signal -> restore(signal) && all }
            .also { endInterval(end) }

    /** Only what this app hid: an unrecorded off setting is the user's (or "Disable Developer options"). */
    private fun putBack(signal: Signal) {
        if (hasRecord(signal)) restore(signal)
    }

    private fun Signal.logged(): HidingSignal =
        when (this) {
            Signal.DEVELOPER_OPTIONS -> HidingSignal.DEVELOPER_OPTIONS
            Signal.USB_DEBUGGING -> HidingSignal.USB_DEBUGGING
            Signal.WIRELESS_DEBUGGING -> HidingSignal.WIRELESS_DEBUGGING
            Signal.ACCESSIBILITY -> HidingSignal.ACCESSIBILITY
            Signal.PRIVATE_DNS -> HidingSignal.PRIVATE_DNS
            Signal.VPN -> HidingSignal.VPN
        }

    /** A value equal to the hidden one was read mid-hide and is the lie, not an original. */
    private fun trustworthy(key: SettingKey, value: String?): Boolean = value != key.hidden

    private fun hasRecord(signal: Signal): Boolean =
        when (signal) {
            Signal.VPN -> HidingVpn.rememberedVpnClient() != null
            else ->
                originals(signal).isNotEmpty() ||
                    run {
                        val hidden = hiddenKeys()
                        signal.keys.any { isRedacted(it) && it.id in hidden }
                    }
        }

    fun isHeld(signal: Signal): Boolean = hasRecord(signal) || isHidden(signal)

    private fun originals(signal: Signal): MutableMap<String, String?> =
        ShizukuSettings.getPreferences()
            .getStringSet(originalsPref(signal), emptySet())
            .orEmpty()
            .associate { entry ->
                val split = entry.indexOf('=')
                // No `=` is a key that was not set, unlike one set to nothing.
                if (split < 0) entry to null else entry.substring(0, split) to entry.substring(split + 1)
            }
            .toMutableMap()

    private fun writeOriginals(signal: Signal, saved: Map<String, String?>) {
        val entries = saved.entries.map { (id, value) -> if (value == null) id else "$id=$value" }
        ShizukuSettings.getPreferences().edit { putStringSet(originalsPref(signal), entries.toSet()) }
    }

    /** Null deletes the key: the only way back to one that was never set, since empty is a value somebody chose. */
    private fun writeKey(key: SettingKey, value: String?): Boolean =
        runCatching {
                val put =
                    when (key.namespace) {
                        "global" -> Settings.Global.putString(resolver, key.name, value)
                        "secure" -> Settings.Secure.putString(resolver, key.name, value)
                        else -> false
                    }
                when {
                    !put -> false
                    // Android 17 reads a redacted switch as 0 whatever was written, so the accepted write is all there
                    // is.
                    isRedacted(key) -> true
                    // An accepted write is not a setting the platform is using.
                    else -> readKey(key) == value
                }
            }
            .getOrDefault(false)
}
