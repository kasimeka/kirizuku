package moe.shizuku.manager

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.edit
import moe.shizuku.manager.control.AllowedAutomationCaller
import moe.shizuku.manager.control.decodeAllowlist
import moe.shizuku.manager.control.encodeAllowlist
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.receiver.BootCompleteReceiver
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.start.DeveloperOptionsPreference
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.afterBoot
import moe.shizuku.manager.stop.stoppedWhileAway
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.toolbox.ringerlock.RingerMode
import moe.shizuku.manager.utils.EmptySharedPreferencesImpl
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.shizuku.server.LastStop
import rikka.shizuku.server.readKernelBootId

/**
 * The app's settings, in the device-protected `settings` preferences. Keys and value formats are what earlier versions
 * stored, so an update keeps them.
 */
@Suppress("TooManyFunctions") // A getter and a setter per stored setting, which is what every caller reads.
object ShizukuSettings {

    const val NAME = "settings"

    /** What the start code writes down for itself. A handover on the same phone also spares the setup screen. */
    internal val KEY_RULES: List<KeyRule> =
        listOf(
            KeyRule.Keys(setOf(Keys.KEY_SETUP_DONE, Keys.KEY_SERVER_EVER_RAN), Keeping.PRIVATE),
            KeyRule.Keys(
                setOf(
                    // The encrypted ADB key and what opens it: of use to this install only, see STORED_ADB_KEY.
                    "adbkey",
                    "adbkey_encryption_mode",
                    "adbkey_software_key",
                    // Left behind by earlier versions.
                    "auth_token",
                    "lastPromptedVersion",
                    "mode",
                    "running_start_method",
                    Keys.KEY_BOOT_COUNT,
                    // Stands for a file on this phone, see NetworkHold.
                    Keys.KEY_NETWORK_HOLDS,
                    Keys.KEY_NETWORK_HOLDS_READY,
                    // Stands for apps that are locked on this phone, see Lockdowns.
                    Keys.KEY_LOCKDOWN,
                    Keys.KEY_TRIAL,
                    // Stand for rules that this phone has, see ProfileCrossings.
                    Keys.KEY_PROFILE_CROSSINGS,
                    Keys.KEY_PROFILE_CROSSINGS_APPLIED,
                    Keys.KEY_PROFILE_CROSSINGS_UNSURE,
                    Keys.KEY_PROFILE_CROSSINGS_SERIALS,
                    Keys.KEY_CONNECTED_APPS,
                    Keys.KEY_CONNECTED_APPS_APPLIED,
                    Keys.KEY_WIFI_FIREWALL_LIFTED,
                    Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD,
                    Keys.KEY_HANDED_OVER_BY,
                    Keys.KEY_LAST_NOTIFIED_UPDATE,
                    Keys.KEY_LAST_ADB_PORT,
                    Keys.KEY_LAST_ADB_PORT_BOOT,
                    Keys.KEY_LAST_ADB_TRANSPORT,
                    Keys.KEY_MANUALLY_STOPPED,
                    Keys.KEY_STOP_MARK,
                    Keys.KEY_LAST_STOP_SEEN,
                    Keys.KEY_PERSIST_ADB_PORT_AUTO,
                    Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD,
                    Keys.KEY_ROOT_WORKED,
                    Keys.KEY_LAST_SERVER,
                    Keys.KEY_STARTED_WITH_ROOT,
                    Keys.KEY_ROOT_NOT_GIVEN,
                    Keys.KEY_SERVER_RAN_SINCE_BOOT,
                    // The mode that the lock is holding, not whether it is on.
                    Keys.KEY_RINGER_LOCK_MODE,
                ),
                Keeping.MOMENTARY,
            ),
        )

    object Keys {
        const val KEY_START_ON_BOOT = "start_on_boot"
        const val KEY_ADB_WITHOUT_DEVELOPER_OPTIONS = "adb_without_developer_options"
        const val KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START = "adb_without_developer_options_after_start"
        const val KEY_WATCHDOG = "watchdog"
        const val KEY_NETWORK_HOLDS = "network_holds"
        const val KEY_NETWORK_HOLDS_READY = "network_holds_ready"
        const val KEY_LOCKDOWN = "lockdown"
        const val KEY_TRIAL = "trial"
        const val KEY_PROFILE_CROSSINGS = "profile_crossings"
        const val KEY_PROFILE_CROSSINGS_APPLIED = "profile_crossings_applied"
        const val KEY_PROFILE_CROSSINGS_UNSURE = "profile_crossings_unsure"
        const val KEY_PROFILE_CROSSINGS_SERIALS = "profile_crossings_serials"
        const val KEY_CONNECTED_APPS = "connected_apps"
        const val KEY_CONNECTED_APPS_APPLIED = "connected_apps_applied"
        const val KEY_WIFI_FIREWALL_LIFTED = "wifi_firewall_lifted"
        const val KEY_SERVER_RAN_SINCE_BOOT = "server_ran_since_boot"
        const val KEY_SERVER_EVER_RAN = "server_ever_ran"
        const val KEY_BOOT_COUNT = "boot_count"
        const val KEY_TCP_MODE = "tcp_mode"
        const val KEY_TCP_PORT = "tcp_port"
        const val KEY_AUTO_DISABLE_USB_DEBUGGING = "auto_disable_usb_debugging"
        const val KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START = "auto_disable_usb_debugging_after_start"
        const val KEY_AUTO_DISABLE_WIRELESS_DEBUGGING = "auto_disable_wireless_debugging"
        const val KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START = "auto_disable_wireless_debugging_after_start"
        const val KEY_RINGER_LOCK = "ringer_lock"
        const val KEY_RINGER_LOCK_MODE = "ringer_lock_mode"
        const val KEY_LIGHT_THEME = "light_theme"
        const val KEY_NIGHT_MODE = "night_mode"
        const val KEY_BLACK_NIGHT_THEME = "black_night_theme"

        /** Black only the page behind the content, leaving cards and dialogs on dark grey. */
        const val KEY_AMOLED_BACKGROUND_ONLY = "amoled_background_only"

        /** #RRGGBB seed for the non-system palette. */
        const val KEY_ACCENT_COLOR = "accent_color"

        /** The material-kolor palette style. */
        const val KEY_PALETTE_STYLE = "palette_style"
        const val KEY_HIGH_CONTRAST = "high_contrast"
        const val KEY_USE_SYSTEM_COLOR = "use_system_color"
        const val KEY_ALWAYS_SHOW_NAVIGATION_BAR = "always_show_navigation_bar"
        const val KEY_SHOW_SCROLL_TO_TOP = "show_scroll_to_top"
        const val KEY_SECURE_QUICK_TILES = "secure_quick_tiles"
        const val KEY_REQUIRE_GRANT_AUTHENTICATION = "require_grant_authentication"
        const val KEY_UPDATE_MODE = "update_mode"
        const val KEY_LAST_NOTIFIED_UPDATE = "last_notified_update"
        const val KEY_LEGACY_PAIRING = "legacy_pairing"
        /** Of versions before [KEY_STOP_MARK]. */
        const val KEY_MANUALLY_STOPPED = "manually_stopped"
        const val KEY_STOP_MARK = "stop_mark"
        const val KEY_LAST_STOP_SEEN = "last_stop_seen"
        const val KEY_LAST_ADB_TRANSPORT = "last_adb_transport"
        const val KEY_LAST_ADB_PORT = "last_adb_port"
        const val KEY_LAST_ADB_PORT_BOOT = "last_adb_port_boot"
        const val KEY_START_METHOD = "start_method"
        const val KEY_ROOT_DROP = "root_drop"
        const val KEY_ROOT_WORKED = "root_worked"
        const val KEY_LAST_SERVER = "last_server"
        const val KEY_STARTED_WITH_ROOT = "started_with_root"
        const val KEY_ROOT_NOT_GIVEN = "root_not_given"
        const val KEY_WAIT_FOR_WIFI = "wait_for_wifi"

        /** Replaced by the Loopback start method; read once, to carry it over. */
        internal const val KEY_FORCE_WIRELESS_DEBUGGING = "force_wireless_debugging"
        const val KEY_PERSIST_ADB_PORT = "persist_adb_port"
        const val KEY_PERSIST_ADB_PORT_AUTO = "persist_adb_port_auto"
        const val KEY_PERSIST_ADB_PORT_DECLINED = "persist_adb_port_declined"
        const val KEY_PERSIST_ADB_PORT_REFUSED_BUILD = "persist_adb_port_refused_build"
        const val KEY_HOTSPOT_DISPLACES_WIFI_BUILD = "hotspot_displaces_wifi_build"
        const val KEY_AUTOMATION_ENABLED = "automation_enabled"
        const val KEY_AUTOMATION_ALLOWLIST = "automation_allowlist"
        const val KEY_SETUP_DONE = "setup_done"

        internal const val KEY_HANDED_OVER_BY = "handed_over_by"
    }

    /** What every start follows (button, boot, watchdog, intents), rather than whichever method worked last. */
    enum class StartMethod(
        /**
         * As preferences, intents and work requests carry it. 2 and 3 belonged to older versions' System and Root: who
         * had chosen those was never told what root now means for the apps.
         */
        val stored: Int
    ) {
        WIRELESS(0),
        USB(1),

        /**
         * Wireless debugging without a network, requested until it stays on. Rests on a platform bug an update can fix.
         */
        LOOPBACK(4),

        /** Through whatever gives root on this phone: no debugging, no pairing and no network. */
        ROOT(5);

        companion object {
            fun fromStored(stored: Int): StartMethod? = entries.firstOrNull { it.stored == stored }
        }
    }

    /** How the last start reached adbd. */
    enum class AdbTransport(val stored: Int) {
        UNKNOWN(0),
        TLS(1),
        TCP(2);

        companion object {
            fun fromStored(stored: Int): AdbTransport? = entries.firstOrNull { it.stored == stored }
        }
    }

    private const val UPDATE_MODE_OFF = 0
    private const val UPDATE_MODE_ON = 1

    const val DEFAULT_TCP_PORT = 54321

    /** A minute of slack, for a package manager that stamps the install and update times in two calls. */
    private const val FRESH_INSTALL_SLACK_MS = 60_000L

    private lateinit var preferences: SharedPreferences

    fun getPreferences(): SharedPreferences = preferences

    private fun bool(key: String, def: Boolean): Boolean = preferences.getBoolean(key, def)

    private fun put(key: String, value: Boolean) = preferences.edit { putBoolean(key, value) }

    private fun put(key: String, value: Int) = preferences.edit { putInt(key, value) }

    private fun put(key: String, value: String?) = preferences.edit { putString(key, value) }

    // Declared in AppBackup, with the keys of the other features that share the file.
    @SuppressLint("UndeclaredStorage")
    private fun settingsStorageContext(context: Context): Context =
        object : ContextWrapper(context.createDeviceProtectedStorageContext()) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                try {
                    super.getSharedPreferences(name, mode)
                } catch (_: IllegalStateException) {
                    // Credential encrypted storage is unavailable until the user unlocks.
                    EmptySharedPreferencesImpl()
                }
        }

    @SuppressLint("UndeclaredStorage")
    fun initialize(context: Context) {
        if (!::preferences.isInitialized) {
            initialize(settingsStorageContext(context).getSharedPreferences(NAME, Context.MODE_PRIVATE))
        }
    }

    /** The preferences every setting is read from and written to; tests hand in their own. */
    internal fun initialize(preferences: SharedPreferences) {
        this.preferences = preferences
    }

    /**
     * Skipping counts as seen. Installs that predate the setup are decided on first read: only a fresh install still
     * has its update time equal to its install time.
     */
    fun isSetupDone(context: Context): Boolean {
        if (preferences.contains(Keys.KEY_SETUP_DONE)) return preferences.getBoolean(Keys.KEY_SETUP_DONE, true)

        val freshInstall =
            try {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                info.lastUpdateTime - info.firstInstallTime < FRESH_INSTALL_SLACK_MS
            } catch (_: PackageManager.NameNotFoundException) {
                true
            }

        put(Keys.KEY_SETUP_DONE, !freshInstall)
        return !freshInstall
    }

    fun setSetupDone() = put(Keys.KEY_SETUP_DONE, true)

    fun getStartMethod(): StartMethod {
        if (preferences.contains(Keys.KEY_FORCE_WIRELESS_DEBUGGING)) {
            if (
                preferences.getBoolean(Keys.KEY_FORCE_WIRELESS_DEBUGGING, false) &&
                    preferences.getInt(Keys.KEY_START_METHOD, StartMethod.WIRELESS.stored) ==
                        StartMethod.WIRELESS.stored
            ) {
                put(Keys.KEY_START_METHOD, StartMethod.LOOPBACK.stored)
            }
            preferences.edit { remove(Keys.KEY_FORCE_WIRELESS_DEBUGGING) }
        }
        if (preferences.contains(Keys.KEY_START_METHOD)) {
            val stored = preferences.getInt(Keys.KEY_START_METHOD, StartMethod.WIRELESS.stored)
            return StartMethod.fromStored(stored) ?: StartMethod.WIRELESS.also { put(Keys.KEY_START_METHOD, it.stored) }
        }
        return StartMethod.LOOPBACK.also { put(Keys.KEY_START_METHOD, it.stored) }
    }

    fun startsOverLoopback(): Boolean = getStartMethod() == StartMethod.LOOPBACK

    fun setStartMethod(method: StartMethod) = put(Keys.KEY_START_METHOD, method.stored)

    /** Whether a server that root starts gives root's powers up for those that ADB has. */
    fun getRootDrop(): Boolean = bool(Keys.KEY_ROOT_DROP, false)

    fun setRootDrop(enable: Boolean) = put(Keys.KEY_ROOT_DROP, enable)

    /** Whether the page about root was gone through, or a start with root shows that it needs none. */
    fun usesRoot(): Boolean = getStartMethod() == StartMethod.ROOT || getRootWorked()

    /** Whether root ever started a server here, to tell a phone that lost root from one without it. */
    fun getRootWorked(): Boolean = bool(Keys.KEY_ROOT_WORKED, false)

    fun setRootWorked(worked: Boolean) = put(Keys.KEY_ROOT_WORKED, worked)

    /** Whether the last start of this app's went through root: what a server says of itself proves nothing. */
    fun getStartedWithRoot(): Boolean = bool(Keys.KEY_STARTED_WITH_ROOT, false)

    fun setStartedWithRoot(withRoot: Boolean) = put(Keys.KEY_STARTED_WITH_ROOT, withRoot)

    /** Since the phone started. */
    fun isRootNotGiven(): Boolean = bool(Keys.KEY_ROOT_NOT_GIVEN, false)

    fun setRootNotGiven(notGiven: Boolean) = put(Keys.KEY_ROOT_NOT_GIVEN, notGiven)

    fun getAutoDisableUsbDebugging(): Boolean = bool(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING, true)

    /** A start with root needs no debugging, so it leaves the switch as it is unless the user chose otherwise. */
    fun getAutoDisableUsbDebuggingAfterStart(method: StartMethod = getStartMethod()): Boolean =
        bool(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START, method != StartMethod.ROOT)

    /** Opt-in: wireless debugging left on is what lets Shizuku restart with no Wi-Fi and USB debugging off. */
    fun getAutoDisableWirelessDebugging(): Boolean = bool(Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING, false)

    fun getAutoDisableWirelessDebuggingAfterStart(): Boolean =
        bool(Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START, false)

    fun getRingerLock(): Boolean = bool(Keys.KEY_RINGER_LOCK, false)

    fun setRingerLock(enable: Boolean) = put(Keys.KEY_RINGER_LOCK, enable)

    /** The one the watch holds. */
    fun getRingerLockMode(): RingerMode? = RingerMode.of(preferences.getInt(Keys.KEY_RINGER_LOCK_MODE, NO_RINGER_MODE))

    fun setRingerLockMode(mode: RingerMode?) = put(Keys.KEY_RINGER_LOCK_MODE, mode?.platform ?: NO_RINGER_MODE)

    private const val NO_RINGER_MODE = -1

    /** The app that this one took over from, for as long as Home says what is left to do by hand. */
    fun getHandedOverBy(): String? = preferences.getString(Keys.KEY_HANDED_OVER_BY, null)

    fun setHandedOverBy(packageName: String?) = put(Keys.KEY_HANDED_OVER_BY, packageName)

    fun getLastNotifiedUpdate(): String = preferences.getString(Keys.KEY_LAST_NOTIFIED_UPDATE, "").orEmpty()

    fun setLastNotifiedUpdate(version: String) = put(Keys.KEY_LAST_NOTIFIED_UPDATE, version)

    fun getAutomationEnabled(): Boolean = bool(Keys.KEY_AUTOMATION_ENABLED, false)

    fun setAutomationEnabled(enable: Boolean) = put(Keys.KEY_AUTOMATION_ENABLED, enable)

    fun getAutomationAllowlist(): List<AllowedAutomationCaller> =
        decodeAllowlist(preferences.getString(Keys.KEY_AUTOMATION_ALLOWLIST, null))

    fun setAutomationAllowlist(callers: List<AllowedAutomationCaller>) =
        put(Keys.KEY_AUTOMATION_ALLOWLIST, encodeAllowlist(callers))

    /** The stored setting, not the receiver's state: the receiver is shared with ADB without Developer options. */
    fun getStartOnBoot(): Boolean = bool(Keys.KEY_START_ON_BOOT, true)

    /** The setting, held back until a start has worked once: on by default, before pairing it could only fail. */
    fun startsOnBoot(): Boolean = getStartOnBoot() && getServerEverRan()

    /** An install from before this was recorded has a remembered port only if a start reached the server. */
    fun getServerEverRan(): Boolean = bool(Keys.KEY_SERVER_EVER_RAN, getLastAdbPort() > 0)

    fun setStartOnBoot(context: Context, enable: Boolean) {
        put(Keys.KEY_START_ON_BOOT, enable)
        updateBootReceiver(context)
    }

    /** Off until the first start ([getDeveloperOptionsHidingPreference]): on, it blocks the pairing screens. */
    fun getAdbWithoutDeveloperOptions(): Boolean = bool(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS, false)

    /** Stored state of Developer options hiding: unset, enabled, or disabled. */
    fun getDeveloperOptionsHidingPreference(): DeveloperOptionsPreference =
        when {
            !preferences.contains(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS) -> DeveloperOptionsPreference.UNSET
            getAdbWithoutDeveloperOptions() -> DeveloperOptionsPreference.ENABLED
            else -> DeveloperOptionsPreference.DISABLED
        }

    fun getAdbWithoutDeveloperOptionsAfterStart(): Boolean =
        bool(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START, true)

    fun setAdbWithoutDeveloperOptions(context: Context, enable: Boolean) {
        put(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS, enable)
        updateBootReceiver(context)
    }

    /** The boot receiver puts the ADB settings back after a reboot too, so either setting needs it. */
    fun updateBootReceiver(context: Context) {
        val needed = getStartOnBoot() || getAdbWithoutDeveloperOptions() || hasNetworkHolds()
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context.packageName, BootCompleteReceiver::class.java.name),
            if (needed) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    private fun hasNetworkHolds() = preferences.getStringSet(Keys.KEY_NETWORK_HOLDS, null).orEmpty().isNotEmpty()

    fun getWatchdog(): Boolean = bool(Keys.KEY_WATCHDOG, true)

    /** Ended by the user's next start and by a confirmed RUNNING; see [StopMark]. */
    fun getStopMark(): StopMark =
        StopMark.fromStored(
            preferences.getString(Keys.KEY_STOP_MARK, null),
            wasStopped = bool(Keys.KEY_MANUALLY_STOPPED, false),
        )

    /**
     * One change at a time, each from what the last one left; returns what the mark was. On disk at once: a process
     * that ends right after must not come back without it.
     */
    @Synchronized
    fun changeStopMark(next: (StopMark) -> StopMark): StopMark {
        val before = getStopMark()
        val after = next(before)
        if (after != before) {
            preferences.edit(commit = true) {
                putString(Keys.KEY_STOP_MARK, after.stored)
                remove(Keys.KEY_MANUALLY_STOPPED)
            }
        }
        return before
    }

    /** Tells a server that died from one never started this boot, which with start on boot off is not an outage. */
    fun getServerRanSinceBoot(): Boolean = bool(Keys.KEY_SERVER_RAN_SINCE_BOOT, false)

    /** A start that was asked for counts: from there on a server that is gone is an outage. */
    fun noteStartWantedSinceBoot() = put(Keys.KEY_SERVER_RAN_SINCE_BOOT, true)

    fun noteServerRan(kind: ServerKind) {
        put(Keys.KEY_SERVER_RAN_SINCE_BOOT, true)
        put(Keys.KEY_SERVER_EVER_RAN, true)
        setRootNotGiven(false)
        if (kind != ServerKind.NOT_RUNNING) put(Keys.KEY_LAST_SERVER, kind.name)
    }

    /** What ran last since the phone started, stored as its server may die while this app is not there to see it. */
    fun getLastServer(): ServerKind {
        val stored = preferences.getString(Keys.KEY_LAST_SERVER, null)
        return ServerKind.entries.firstOrNull { it.name == stored } ?: ServerKind.NOT_RUNNING
    }

    fun isWatchdogStartAllowed(): Boolean = startsOnBoot() || getServerRanSinceBoot()

    /** BOOT_COUNT needs no clock, and WorkManager starts the app at boot even with the boot receiver disabled. */
    @Synchronized
    fun noteBootIfNeeded(context: Context) {
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (bootCount <= 0) {
            Log.event(StateMachineEvent(BOOT_COUNT_UNREADABLE))
            return
        }
        if (bootCount == preferences.getInt(Keys.KEY_BOOT_COUNT, -1)) return
        // Before the count: a process that ends in between does it again.
        val _ = changeStopMark { it.afterBoot(startsOnBoot()) }
        preferences.edit {
            putInt(Keys.KEY_BOOT_COUNT, bootCount)
            putBoolean(Keys.KEY_SERVER_RAN_SINCE_BOOT, false)
            remove(Keys.KEY_LAST_SERVER)
            remove(Keys.KEY_STARTED_WITH_ROOT)
            remove(Keys.KEY_ROOT_NOT_GIVEN)
        }
    }

    /** After [noteBootIfNeeded], which ends only what was stopped before the boot. Each stop counts once. */
    fun noteStopWhileAway() {
        val stop = LastStop.read() ?: return
        if (stop.toString() == preferences.getString(Keys.KEY_LAST_STOP_SEEN, null)) return
        val _ = changeStopMark {
            it.stoppedWhileAway(stop, readKernelBootId(), UserHandleCompat.myUserId(), startsOnBoot())
        }
        noteStopSeen(stop)
    }

    fun noteStopSeen(stop: LastStop?) = put(Keys.KEY_LAST_STOP_SEEN, stop?.toString().orEmpty())

    fun getLastAdbTransport(): AdbTransport =
        AdbTransport.fromStored(preferences.getInt(Keys.KEY_LAST_ADB_TRANSPORT, AdbTransport.UNKNOWN.stored))
            ?: AdbTransport.UNKNOWN

    fun setLastAdbTransport(transport: AdbTransport) = put(Keys.KEY_LAST_ADB_TRANSPORT, transport.stored)

    /** -1 when none recorded. A hint, probed before use: wireless ports are random per boot. */
    fun getLastAdbPort(): Int = preferences.getInt(Keys.KEY_LAST_ADB_PORT, -1)

    fun setLastAdbPort(port: Int) = put(Keys.KEY_LAST_ADB_PORT, port)

    /** The boot count when [getLastAdbPort] was recorded, or -1. */
    fun getLastAdbPortBoot(): Int = preferences.getInt(Keys.KEY_LAST_ADB_PORT_BOOT, -1)

    fun setLastAdbPortBoot(bootCount: Int) = put(Keys.KEY_LAST_ADB_PORT_BOOT, bootCount)

    /** Unattended restarts wait for Wi-Fi; user-initiated starts never do. */
    fun getWaitForWifi(): Boolean = bool(Keys.KEY_WAIT_FOR_WIFI, true)

    fun setWaitForWifi(enable: Boolean) = put(Keys.KEY_WAIT_FOR_WIFI, enable)

    /** persist.adb.tcp.port is in adbd's SELinux context, so only some devices let the shell write it. */
    fun getPersistAdbPort(): Boolean = bool(Keys.KEY_PERSIST_ADB_PORT, false)

    fun setPersistAdbPort(enable: Boolean) = put(Keys.KEY_PERSIST_ADB_PORT, enable)

    /** Written by the no-network fallback, which may then take it back. */
    fun getPersistAdbPortAuto(): Boolean = bool(Keys.KEY_PERSIST_ADB_PORT_AUTO, false)

    fun setPersistAdbPortAuto(auto: Boolean) = put(Keys.KEY_PERSIST_ADB_PORT_AUTO, auto)

    fun getPersistAdbPortDeclined(): Boolean = bool(Keys.KEY_PERSIST_ADB_PORT_DECLINED, false)

    fun setPersistAdbPortDeclined(declined: Boolean) = put(Keys.KEY_PERSIST_ADB_PORT_DECLINED, declined)

    /** Per build fingerprint, so an OTA that may change the policy gets asked again. */
    fun getPersistAdbPortRefusedBuild(): String? = preferences.getString(Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD, null)

    fun setPersistAdbPortRefusedBuild(fingerprint: String?) = put(Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD, fingerprint)

    /** What was seen wins over what the platform claims its radio can do. */
    fun getHotspotDisplacesWifiBuild(): String? = preferences.getString(Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD, null)

    fun setHotspotDisplacesWifiBuild(fingerprint: String?) = put(Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD, fingerprint)

    fun setWatchdog(context: Context, enable: Boolean) {
        if (enable) WatchdogService.start(context) else WatchdogService.stop(context)
        put(Keys.KEY_WATCHDOG, enable)
        // After the preference, which schedule() reads to decide whether the alarm should exist.
        if (enable) WatchdogAlarmReceiver.schedule(context) else WatchdogAlarmReceiver.cancel(context)
    }

    fun getTcpMode(): Boolean = bool(Keys.KEY_TCP_MODE, false)

    fun setTcpMode(enable: Boolean) = put(Keys.KEY_TCP_MODE, enable)

    fun getTcpPort(): Int =
        preferences.getString(Keys.KEY_TCP_PORT, DEFAULT_TCP_PORT.toString())?.toIntOrNull() ?: DEFAULT_TCP_PORT

    fun setTcpPort(port: Int?) =
        if (port != null) put(Keys.KEY_TCP_PORT, port.toString()) else preferences.edit { remove(Keys.KEY_TCP_PORT) }

    fun getLegacyPairing(): Boolean = bool(Keys.KEY_LEGACY_PAIRING, false)

    const val NIGHT_MODE_FOLLOW_SYSTEM = -1
    const val NIGHT_MODE_NO = 1
    const val NIGHT_MODE_YES = 2

    fun getNightMode(): Int {
        val default = if (EnvironmentUtils.isWatch()) NIGHT_MODE_YES else NIGHT_MODE_FOLLOW_SYSTEM
        return preferences.getInt(Keys.KEY_NIGHT_MODE, default)
    }

    fun getAlwaysShowNavigationBar(): Boolean = bool(Keys.KEY_ALWAYS_SHOW_NAVIGATION_BAR, false)

    fun setAlwaysShowNavigationBar(enable: Boolean) = put(Keys.KEY_ALWAYS_SHOW_NAVIGATION_BAR, enable)

    fun getShowScrollToTop(): Boolean = bool(Keys.KEY_SHOW_SCROLL_TO_TOP, true)

    fun setShowScrollToTop(enable: Boolean) = put(Keys.KEY_SHOW_SCROLL_TO_TOP, enable)

    /** Only changes are refused while locked; the tiles still show their state. */
    fun getSecureQuickTiles(): Boolean = bool(Keys.KEY_SECURE_QUICK_TILES, false)

    fun setSecureQuickTiles(enable: Boolean) = put(Keys.KEY_SECURE_QUICK_TILES, enable)

    /** Revoking never asks. */
    fun getRequireGrantAuthentication(): Boolean = bool(Keys.KEY_REQUIRE_GRANT_AUTHENTICATION, false)

    fun setRequireGrantAuthentication(enable: Boolean) = put(Keys.KEY_REQUIRE_GRANT_AUTHENTICATION, enable)

    fun isCheckForUpdatesEnabled(): Boolean =
        preferences.getInt(Keys.KEY_UPDATE_MODE, UPDATE_MODE_ON) != UPDATE_MODE_OFF

    fun setCheckForUpdatesEnabled(enable: Boolean) =
        put(Keys.KEY_UPDATE_MODE, if (enable) UPDATE_MODE_ON else UPDATE_MODE_OFF)
}
