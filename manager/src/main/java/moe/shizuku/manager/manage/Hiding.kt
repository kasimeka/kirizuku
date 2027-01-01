package moe.shizuku.manager.manage

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.HidingEnd
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.HidingInterval
import moe.shizuku.manager.log.HidingSignal
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Opened
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.start.AdbEnvironment
import moe.shizuku.manager.start.SettingTable
import moe.shizuku.manager.start.askedAdbEnvironment
import moe.shizuku.manager.start.assumedAdbEnvironment
import moe.shizuku.manager.start.writeSetting
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.shizuku.Shizuku

/** A wall-clock time, the clock exit records use, so it cannot be mixed with an [ElapsedMs]. */
@JvmInline value class WallMs(val value: Long)

/** What a pass decided: the app in front, every app something is hidden for, and the grace's own pass. */
data class Reconciled(val front: UserPackage?, val hidingFor: Set<UserPackage>, val grace: GracePass)

/** What the countdown notification asked of the next pass, which is the only thing that changes a hold. */
object HoldRequests {
    private val pending = AtomicReference<Set<GraceRequest>>(emptySet())

    fun ask(request: GraceRequest) {
        pending.updateAndGet { it + request }
    }

    internal fun take(): Set<GraceRequest> = pending.getAndSet(emptySet())
}

/** One setting a restrictive app reads, and [hidden], the value it should see instead. */
data class SettingKey(
    val table: SettingTable,
    val name: String,
    val hidden: String,
    /**
     * Written back when nothing was recorded; null where only the user's own value will do (service list, DNS host).
     */
    val visible: String? = null,
    val readBack: ReadBack = ReadBack.EXACT,
) {
    val id: String
        get() = "${table.wire}/$name"
}

/** How a written value is recognised when read back. */
enum class ReadBack {
    EXACT,

    /** A list of components the platform may reorder and shorten the class names of. */
    COMPONENT_LIST,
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
        listOf(SettingKey(GLOBAL, "development_settings_enabled", "0", visible = "1")),
    ),
    USB_DEBUGGING(
        R.string.usb_debugging,
        listOf(SettingKey(GLOBAL, "adb_enabled", "0", visible = "1")),
    ),
    WIRELESS_DEBUGGING(
        R.string.wireless_debugging,
        listOf(SettingKey(GLOBAL, "adb_wifi_enabled", "0", visible = "1")),
    ),
    ACCESSIBILITY(
        R.string.accessibility_services,
        // The list first both ways: the switch on with an empty list is turned back off by the platform, for good.
        listOf(
            SettingKey(SECURE, "enabled_accessibility_services", "", readBack = ReadBack.COMPONENT_LIST),
            SettingKey(SECURE, "accessibility_enabled", "0", visible = "1"),
        ),
    ),

    /** The hostname too: an app reading settings would still find it with the mode off. */
    PRIVATE_DNS(
        R.string.hiding_signal_private_dns,
        listOf(
            SettingKey(GLOBAL, "private_dns_mode", "off"),
            SettingKey(GLOBAL, "private_dns_specifier", ""),
        ),
    ),

    /** Not a setting: hidden by stopping the VPN client, so the device's tunnel really goes down. */
    VPN(
        R.string.hiding_signal_vpn,
        emptyList(),
    ),
}

/**
 * Lists are a rule, not a state: [reconcile] hides the signals naming the app in front or an app still in its grace,
 * and puts back the rest. Every write is read back, and originals are restored exactly (a never-set key is deleted, not
 * emptied).
 */
object Hiding {

    private const val PREF_PREFIX_ORIGINALS = "hiding_originals_"
    private const val PREF_HIDDEN_KEYS = "hiding_hidden_keys"
    private const val PREF_HIDDEN_SINCE = "hiding_since"

    /** What is on hold now, which a backup leaves out. */
    internal val KEY_RULES: List<KeyRule> =
        listOf(
            KeyRule.Prefix(PREF_PREFIX_ORIGINALS, Keeping.MOMENTARY),
            KeyRule.Keys(
                setOf(PREF_HIDDEN_KEYS, PREF_HIDDEN_SINCE, "hiding_paused", "hiding_vpn_client"),
                Keeping.MOMENTARY,
            ),
        )

    const val ACTION_RESTORE_HIDING = "moe.shizuku.manager.action.RESTORE_HIDING"
    const val ACTION_RESUME_HIDING = "moe.shizuku.manager.action.RESUME_HIDING"
    const val ACTION_RESTORE_HOLDS = "moe.shizuku.manager.action.RESTORE_HOLDS"
    const val ACTION_ADD_MINUTE = "moe.shizuku.manager.action.ADD_HOLD_MINUTE"
    const val ACTION_HOLD_DEADLINE = "moe.shizuku.manager.action.HOLD_DEADLINE"

    private fun originalsPref(signal: Signal) = "$PREF_PREFIX_ORIGINALS${signal.name}"

    /**
     * Null when never set, unlike empty (an emptied accessibility list); the shell's `settings get` can't tell them
     * apart.
     */
    private fun readKey(key: SettingKey): String? = runCatching { resolver.getString(key.table, key.name) }.getOrNull()

    private val resolver: ContentResolver
        get() = ShizukuApplication.application.contentResolver

    private fun ContentResolver.getString(table: SettingTable, name: String): String? =
        when (table) {
            GLOBAL -> Settings.Global.getString(this, name)
            SECURE -> Settings.Secure.getString(this, name)
        }

    /** Checked before every pass: without the shell nobody can say which app is in front. */
    fun shellAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Android 17 redacts the debugging switches to 0, so for those the remembered write ([markHidden]) answers. */
    fun isHidden(signal: Signal): Boolean =
        when (signal) {
            VPN -> HidingVpn.vpnTakenDown()
            else ->
                signal.keys.all { key ->
                    if (isRedacted(key)) key.id in hiddenKeys() else readKey(key) == key.hidden
                }
        }

    private fun isRedacted(key: SettingKey): Boolean =
        key.table == GLOBAL && EnvironmentUtils.isDebugSwitchReadRedacted(key.name)

    private fun hiddenKeys(): Set<String> =
        ShizukuSettings.getPreferences().getStringSet(PREF_HIDDEN_KEYS, emptySet()).orEmpty().toSet()

    private fun markHidden(key: SettingKey, hidden: Boolean) {
        val keys = if (hidden) hiddenKeys() + key.id else hiddenKeys() - key.id
        // On disk at once: on Android 17 nothing else tells that the switch is off because it is hidden.
        ShizukuSettings.getPreferences().edit(commit = true) { putStringSet(PREF_HIDDEN_KEYS, keys) }
    }

    /** 0 when nothing is hidden. */
    private fun hiddenSince(): Long = ShizukuSettings.getPreferences().getLong(PREF_HIDDEN_SINCE, 0L)

    private fun forgetHiddenSince() {
        ShizukuSettings.getPreferences().edit { remove(PREF_HIDDEN_SINCE) }
    }

    /**
     * Derived from the foreground each pass rather than tracked, so a process killed mid-hide recovers next pass. Only
     * the grace's holds are carried between passes, and only in memory: a restarted process restores.
     */
    @Synchronized
    fun reconcile(): Reconciled {
        val foreground = HidingForeground.foreground()

        // An app we just launched counts as in front until it is: by then it may already have read the settings.
        val opening = HidingOpening.settle(foreground, HidingForeground.foregroundResumedAt)

        HidingCloses.forgetCloseOnceReopened(foreground)

        // A system overlay such as BiometricPrompt leaves no foreground; the hide holds until another app resumes.
        val candidate = foreground ?: lastFront
        val closed = closedSinceHiding(setOfNotNull(candidate, lastFront) + holds.holds.keys)
        val inFront = opening ?: candidate?.takeIf { it !in closed && HidingCloses.mayActFor(it) }

        val observation =
            GraceObservation(
                now = ElapsedMs(SystemClock.elapsedRealtime()),
                front = inFront,
                listed = listedGraces(),
                closed = closed,
                requests = HoldRequests.take(),
            )
        val pass = HidingGrace.pass(holds, observation)
        holds = pass.state

        val held = Signal.entries.map { applyRule(it, pass.hideFor, inFront) }
        val hidingFor = if (held.any { it }) pass.hideFor else emptySet()

        pass.changes.forEach { Log.event(it.logged()) }
        if (hidingBefore && hidingFor.isEmpty()) endInterval(endOf(pass.changes, closed))
        hidingBefore = hidingFor.isNotEmpty()
        lastFront = inFront?.takeIf { it in hidingFor }
        noteEpisodes(hidingFor)

        if (hidingFor.isEmpty()) {
            forgetHiddenSince()
            HidingCloses.managerStops.clear()
        }
        return Reconciled(inFront, hidingFor, pass)
    }

    /** Written only from [HidingGrace.pass]'s result, or emptied with everything else in [restoreAll]. */
    private var holds = GraceState.EMPTY

    private var hidingBefore = false

    /**
     * When each app hidden for joined, in wall time to compare with exit records: a close before that is history, and
     * one after ends its hold.
     */
    private val episodes = HashMap<UserPackage, WallMs>()

    private fun noteEpisodes(hidingFor: Set<UserPackage>) {
        episodes.keys.retainAll(hidingFor)
        val now = WallMs(System.currentTimeMillis())
        hidingFor.forEach { episodes.putIfAbsent(it, now) }
    }

    /** Recorded as closes, so a closed app still named in front is not acted for until it is opened again. */
    private fun closedSinceHiding(apps: Set<UserPackage>): Set<UserPackage> =
        apps.filterTo(mutableSetOf()) { app ->
            episodes[app]?.let { HidingCloses.recordClose(app, it.value) } != null
        }

    private fun listedGraces(): Map<UserPackage, Grace> {
        val default = HidingGraceSettings.default()
        val overrides = HidingGraceSettings.overrides()
        return activeListedPackages().associateWith { HidingGrace.graceFor(it, default, overrides) }
    }

    /** The hidden window cannot be watched over adb, so the interval's record is the only account of why it ended. */
    private fun endOf(changes: List<HoldChange>, closed: Set<UserPackage>): HidingEnd {
        val ends = changes.mapNotNullTo(mutableSetOf()) { (it as? Ended)?.why }
        return when {
            closed.isNotEmpty() || HoldEnd.CLOSED_BY_USER in ends -> HidingEnd.CLOSED_BY_USER
            HoldEnd.RESTORED_NOW in ends -> HidingEnd.RESTORED_BY_HAND
            HoldEnd.EXPIRED in ends -> HidingEnd.GRACE_EXPIRED
            HoldEnd.UNLISTED in ends -> HidingEnd.LISTS_CHANGED
            else -> HidingEnd.LEFT
        }
    }

    private fun HoldChange.logged(): HidingEvent {
        val name = PackageName(app.packageName)
        return when (this) {
            is Started -> HidingEvent(HOLD_STARTED, name, graceMinutes = grace.value)
            is Extended -> HidingEvent(HOLD_EXTENDED, name)
            is Ended ->
                HidingEvent(
                    when (why) {
                        EXPIRED -> HOLD_EXPIRED
                        CLOSED_BY_USER -> HOLD_CLOSED_BY_USER
                        UNLISTED -> HOLD_UNLISTED
                        RESTORED_NOW -> HOLD_RESTORED_NOW
                    },
                    name,
                )
        }
    }

    /** Whether [signal] is hidden afterwards: while the app in front or any held app lists it. */
    private fun applyRule(signal: Signal, hideFor: Set<UserPackage>, inFront: UserPackage?): Boolean {
        val apps = HidingLists.appsFor(signal)
        val owner = inFront?.takeIf { it in apps && it in hideFor } ?: hideFor.firstOrNull { it in apps }
        return when {
            apps.isEmpty() -> {
                putBack(signal)
                false
            }
            // Never cut the connection the watch works through, whatever a list or a hold says.
            carriesSession(signal) -> {
                putBack(signal)
                false
            }
            owner != null -> {
                if (!isHidden(signal)) hide(signal, owner)
                isHidden(signal)
            }
            else -> {
                putBack(signal)
                false
            }
        }
    }

    private var lastFront: UserPackage? = null

    /** An interval being hidden for, and the copy it is for: its record names only the package. */
    private class OpenInterval(val app: UserPackage, val opened: Opened<HidingInterval>)

    /** Written once when it ends. */
    private var interval: OpenInterval? = null

    /** The interval for [app], begun at its first hide; one for another app ends first. */
    @Synchronized
    private fun intervalFor(app: UserPackage): HidingInterval {
        val open = interval
        if (open != null && open.app == app) return open.opened.record
        if (open != null) endInterval(OTHER_APP_LISTED)
        val opened = Log.open(HidingInterval(PackageName(app.packageName)))
        interval = OpenInterval(app, opened)
        return opened.record
    }

    @Synchronized
    private fun endInterval(end: HidingEnd) {
        val open = interval?.opened ?: return
        interval = null
        open.record.end = end
        open.end()
    }

    /** Puts back what an interval hid, or what one left behind when the process died during it. */
    @Synchronized
    private fun noteRestore(signal: Signal, restored: Boolean) {
        val open = interval?.opened
        val logged = signal.logged()
        when {
            open != null && restored -> open.record.restored.add(logged)
            open != null -> open.record.restoreFailed.add(logged)
            restored -> Log.event(HidingEvent(LEFTOVER_RESTORED, signal = logged))
            else -> Log.event(HidingEvent(LEFTOVER_RESTORE_FAILED, signal = logged))
        }
    }

    @Synchronized
    private fun noteSkippedRestore(signal: Signal) {
        interval?.opened?.record?.restoreSkipped?.add(signal.logged())
    }

    fun carriesSession(signal: Signal): Boolean =
        !HidingForeground.hasUsageAccess() &&
            hidingStopsShizuku(signal) { ShizukuApplication.application.assumedAdbEnvironment() }

    /** As [carriesSession], where a switch counts as on only when the server says so, as the app may not read it. */
    private fun endsServer(key: SettingKey, value: String?): Boolean =
        value == key.hidden &&
            Signal.entries.any { signal ->
                key in signal.keys &&
                    hidingStopsShizuku(signal) { ShizukuApplication.application.askedAdbEnvironment() }
            }

    fun isListed(app: UserPackage): Boolean =
        Signal.entries.any { signal -> app in HidingLists.appsFor(signal) && !carriesSession(signal) }

    fun activeListedPackages(): Set<UserPackage> = buildSet {
        Signal.entries.forEach { signal -> if (!carriesSession(signal)) addAll(HidingLists.appsFor(signal)) }
    }

    fun isAccessibilityHiddenFor(app: UserPackage): Boolean =
        app in HidingLists.appsFor(ACCESSIBILITY) && isHidden(ACCESSIBILITY)

    /**
     * Stops [HidingOpening.restartForLaunch] made this hiding interval, per copy: an unmatched stop's exit record reads
     * as the user closing the app, and the settings come back while it is open.
     */
    internal class ManagerStops {
        private val stops = HashMap<UserPackage, MutableList<Long>>()

        @Synchronized
        fun record(app: UserPackage, at: Long) {
            stops.getOrPut(app) { mutableListOf() }.add(at)
        }

        /** Each stop accounts for at most one exit, the closest within the slack: a stop leaves exactly one record. */
        @Synchronized
        fun userExits(app: UserPackage, exits: List<Long>): List<Long> {
            val unmatched = exits.toMutableList()
            stops[app].orEmpty().sorted().forEach { stop ->
                unmatched
                    .filter { kotlin.math.abs(it - stop) <= LOOPBACK_STOP_SLACK_MS }
                    .minByOrNull { kotlin.math.abs(it - stop) }
                    ?.let { unmatched.remove(it) }
            }
            return unmatched
        }

        /** Matched before the time filter: a restart's exit comes before the hide began. */
        @Synchronized
        fun latestUserExit(app: UserPackage, exits: List<Long>, sinceMillis: Long): Long? =
            userExits(app, exits).filter { it >= sinceMillis }.maxOrNull()

        @Synchronized
        fun forget(app: UserPackage, at: Long) {
            stops[app]?.remove(at)
        }

        @Synchronized fun clear() = stops.clear()
    }

    private const val LOOPBACK_STOP_SLACK_MS = 3_000L

    /** Originals are recorded before the first write and never overwritten, so a second hide cannot record the lie. */
    @Synchronized
    internal fun hide(signal: Signal, app: UserPackage): Boolean {
        // Under the lock of the restore: a stop leaves its mark before it restores, so nothing is hidden after that.
        if (!BackgroundPart.HIDING_WATCH.mayRunNow()) return false
        val record = intervalFor(app)
        val hidden = hideSignal(signal)
        if (hidden) record.hidden.add(signal.logged()) else record.hideFailed.add(signal.logged())
        return hidden
    }

    private fun hideSignal(signal: Signal): Boolean {
        if (signal == VPN) return HidingVpn.takeVpnDown()
        if (isHidden(signal)) return true

        // Exit records are compared against this.
        if (hiddenSince() == 0L) {
            ShizukuSettings.getPreferences().edit { putLong(PREF_HIDDEN_SINCE, System.currentTimeMillis()) }
        }

        val saved = originals(signal)
        signal.keys.filterNot { saved.containsKey(it.id) }.forEach { recordOriginal(it, saved) }
        writeOriginals(signal, saved)

        val written =
            signal.keys.map { key ->
                // Before the write: where nobody can read the key, the mark is all that tells of it later.
                val isNewlyMarked = isRedacted(key) && key.id !in hiddenKeys()
                if (isNewlyMarked) markHidden(key, true)
                val wrote = writeKey(key, key.hidden)
                if (!wrote && isNewlyMarked) markHidden(key, false)
                wrote
            }
        return written.all { it }
    }

    private fun recordOriginal(key: SettingKey, saved: MutableMap<String, String?>) {
        if (isRedacted(key)) {
            // Off too, as the mark tells what is hidden here. Without an answer nothing is recorded.
            if (key.id !in hiddenKeys()) askServerFor(key)?.let { saved[key.id] = it }
            return
        }
        val current = readKey(key)
        if (trustworthy(key, current)) saved[key.id] = current
    }

    /** A key that will not go back keeps its recorded value, so the restore is tried again. */
    private fun restore(signal: Signal): Boolean {
        if (signal == VPN) return HidingVpn.bringVpnBack().also { noteRestore(signal, it) }

        val saved = originals(signal)
        val restored = signal.keys.map { restoreKey(it, saved) }
        writeOriginals(signal, saved)
        return restored.all { it }.also { noteRestore(signal, it) }
    }

    private fun restoreKey(key: SettingKey, saved: MutableMap<String, String?>): Boolean {
        if (isRedacted(key)) return bringRedactedBack(key, saved)
        if (!saved.containsKey(key.id)) return true

        val value = saved.remove(key.id)
        val restored = writeBack(key, valueAfterHiding(key, value, readKey(key)))
        if (!restored) saved[key.id] = value
        return restored
    }

    /** Where nobody could tell what a key was, its mark is the only sign that it was hidden. */
    private fun bringRedactedBack(key: SettingKey, saved: MutableMap<String, String?>): Boolean {
        if (key.id !in hiddenKeys() && !saved.containsKey(key.id)) return true

        val wanted = redactedAfterHiding(key, saved[key.id], askServerFor(key))
        // Nothing to write where it was off before.
        val isBack = wanted == null || wanted == key.hidden || writeKey(key, wanted)
        if (isBack) {
            val _ = saved.remove(key.id)
            markHidden(key, false)
        }
        return isBack
    }

    private fun askServerFor(key: SettingKey): String? =
        readAsServer(key.name)?.let { if (it == NEVER_SET) key.hidden else it }

    /** False only when a write would not take. */
    private fun writeBack(key: SettingKey, value: String?): Boolean {
        if (!trustworthy(key, value)) {
            Signal.entries.firstOrNull { key in it.keys }?.let(::noteSkippedRestore)
            return true
        }

        return writeKey(key, value)
    }

    /** Puts back everything hidden, ends every hold, and ends the interval hidden for with [end]. */
    @Synchronized
    fun restoreAll(end: HidingEnd): Boolean {
        forgetHolds()
        return Signal.entries
            .filter(::hasRecord)
            .fold(true) { all, signal -> restore(signal) && all }
            .also { endInterval(end) }
    }

    private fun forgetHolds() {
        holds = GraceState.EMPTY
        episodes.clear()
        hidingBefore = false
        lastFront = null
    }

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
            VPN -> HidingVpn.rememberedVpnClient() != null
            else ->
                originals(signal).isNotEmpty() ||
                    run {
                        val hidden = hiddenKeys()
                        signal.keys.any { isRedacted(it) && it.id in hidden }
                    }
        }

    /** Whether anything this app hid is still to be put back. */
    fun isAnyHeld(): Boolean = Signal.entries.any(::hasRecord)

    fun unrestored(): Set<Signal> = Signal.entries.filterTo(mutableSetOf(), ::hasRecord)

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
        // On disk before the setting changes, or a process killed in between would leave it hidden for good.
        ShizukuSettings.getPreferences().edit(commit = true) { putStringSet(originalsPref(signal), entries.toSet()) }
    }

    /** Null deletes the key: the only way back to one that was never set, since empty is a value somebody chose. */
    private fun writeKey(key: SettingKey, value: String?): Boolean {
        val reads = { sameSettingValue(key.readBack, readKey(key), value) }
        return ShizukuApplication.appContext
            .writeSetting(
                key.table,
                key.name,
                value,
                reads.takeUnless { isRedacted(key) },
                endsServer = { endsServer(key, value) },
            )
            .took
    }
}

/** The server is a child of adbd, so switching off its transport kills it mid-hide, and the watchdog loops. */
internal fun hidingStopsShizuku(signal: Signal, environment: () -> AdbEnvironment): Boolean {
    val off =
        when (signal) {
            // adbd runs while either switch is on: one carries the server when it is the only one on.
            WIRELESS_DEBUGGING -> AdbEnvironment.Event.WirelessDebugging(on = false)
            USB_DEBUGGING -> AdbEnvironment.Event.UsbDebugging(on = false)
            DEVELOPER_OPTIONS,
            ACCESSIBILITY,
            PRIVATE_DNS,
            VPN -> return false
        }
    return ShizukuStops in environment().lossesFrom(off)
}

/**
 * What [key] is to be after the hide: its [original], unless [current] shows that somebody changed it meanwhile. A
 * service turned on during the hide joins those that were on before.
 */
internal fun valueAfterHiding(key: SettingKey, original: String?, current: String?): String? =
    when {
        current == null || sameSettingValue(key.readBack, current, key.hidden) -> original
        key.readBack == ReadBack.COMPONENT_LIST ->
            (original.orEmpty().split(':') + current.split(':')).filter { it.isNotEmpty() }.distinct().joinToString(":")
        else -> current
    }

/** As [valueAfterHiding] for a key that Android hides from this app; null for an answer that nobody could give. */
internal fun redactedAfterHiding(key: SettingKey, recorded: String?, current: String?): String? =
    valueAfterHiding(key, recorded ?: key.visible, current)

/** Whether [read] is the [written] value the platform kept. */
internal fun sameSettingValue(readBack: ReadBack, read: String?, written: String?): Boolean =
    when (readBack) {
        ReadBack.EXACT -> read == written
        ReadBack.COMPONENT_LIST -> componentsOf(read) == componentsOf(written)
    }

private fun componentsOf(services: String?): Set<String> =
    services.orEmpty().split(':').mapNotNull(::fullComponentName).toSet()

/** `pkg/.Cls` and `pkg/pkg.Cls` are one component, as `ComponentName.unflattenFromString` reads them. */
private fun fullComponentName(flat: String): String? {
    val slash = flat.indexOf('/')
    if (slash <= 0 || slash == flat.lastIndex) return null
    val pkg = flat.substring(0, slash)
    val cls = flat.substring(slash + 1)
    return "$pkg/" + if (cls.startsWith('.')) pkg + cls else cls
}
