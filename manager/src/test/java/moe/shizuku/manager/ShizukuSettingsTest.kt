package moe.shizuku.manager

import android.content.SharedPreferences
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ShizukuSettings.StartMethod
import moe.shizuku.manager.start.DeveloperOptionsPreference
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What an update must keep: the start method's stored ints and its one-time migrations, read as they were written. */
class ShizukuSettingsTest {

    private val stored = FakePreferences()

    private fun withStored(vararg values: Pair<String, Any>) {
        stored.values.putAll(values)
        ShizukuSettings.initialize(stored)
    }

    @Test
    fun `the start methods keep the ints earlier versions stored`() {
        assertEquals(
            mapOf(StartMethod.WIRELESS to 0, StartMethod.USB to 1, StartMethod.LOOPBACK to 4, StartMethod.ROOT to 5),
            StartMethod.entries.associateWith { it.stored },
        )
        StartMethod.entries.forEach { assertEquals(it, StartMethod.fromStored(it.stored)) }
        listOf(-1, 2, 3, 6).forEach { assertEquals(null, StartMethod.fromStored(it)) }
    }

    @Test
    fun `only a start over adb turns usb debugging off afterwards by itself`() {
        withStored()
        assertEquals(
            mapOf(
                StartMethod.WIRELESS to true,
                StartMethod.USB to true,
                StartMethod.LOOPBACK to true,
                StartMethod.ROOT to false,
            ),
            StartMethod.entries.associateWith { ShizukuSettings.getAutoDisableUsbDebuggingAfterStart(it) },
        )
        withStored(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START to true)
        assertEquals(true, ShizukuSettings.getAutoDisableUsbDebuggingAfterStart(StartMethod.ROOT))
    }

    @Test
    fun `the keys are the ones earlier versions stored under`() {
        assertEquals(
            listOf(
                "start_on_boot",
                "adb_without_developer_options",
                "adb_without_developer_options_after_start",
                "watchdog",
                "server_ran_since_boot",
                "server_ever_ran",
                "boot_count",
                "network_holds",
                "network_holds_ready",
                "lockdown",
                "trial",
                "profile_crossings",
                "profile_crossings_applied",
                "profile_crossings_unsure",
                "profile_crossings_serials",
                "connected_apps",
                "connected_apps_applied",
                "wifi_firewall_lifted",
                "tcp_mode",
                "tcp_port",
                "auto_disable_usb_debugging",
                "auto_disable_usb_debugging_after_start",
                "auto_disable_wireless_debugging",
                "auto_disable_wireless_debugging_after_start",
                "ringer_lock",
                "ringer_lock_mode",
                "light_theme",
                "night_mode",
                "black_night_theme",
                "amoled_background_only",
                "accent_color",
                "palette_style",
                "high_contrast",
                "use_system_color",
                "always_show_navigation_bar",
                "show_scroll_to_top",
                "secure_quick_tiles",
                "require_grant_authentication",
                "update_mode",
                "last_notified_update",
                "legacy_pairing",
                "manually_stopped",
                "stop_mark",
                "last_stop_seen",
                "last_adb_transport",
                "last_adb_port",
                "last_adb_port_boot",
                "start_method",
                "root_drop",
                "root_worked",
                "last_server",
                "started_with_root",
                "root_not_given",
                "wait_for_wifi",
                "force_wireless_debugging",
                "persist_adb_port",
                "persist_adb_port_auto",
                "persist_adb_port_declined",
                "persist_adb_port_refused_build",
                "hotspot_displaces_wifi_build",
                "automation_enabled",
                "automation_allowlist",
                "setup_done",
                "handed_over_by",
            ),
            listOf(
                Keys.KEY_START_ON_BOOT,
                Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS,
                Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START,
                Keys.KEY_WATCHDOG,
                Keys.KEY_SERVER_RAN_SINCE_BOOT,
                Keys.KEY_SERVER_EVER_RAN,
                Keys.KEY_BOOT_COUNT,
                Keys.KEY_NETWORK_HOLDS,
                Keys.KEY_NETWORK_HOLDS_READY,
                Keys.KEY_LOCKDOWN,
                Keys.KEY_TRIAL,
                Keys.KEY_PROFILE_CROSSINGS,
                Keys.KEY_PROFILE_CROSSINGS_APPLIED,
                Keys.KEY_PROFILE_CROSSINGS_UNSURE,
                Keys.KEY_PROFILE_CROSSINGS_SERIALS,
                Keys.KEY_CONNECTED_APPS,
                Keys.KEY_CONNECTED_APPS_APPLIED,
                Keys.KEY_WIFI_FIREWALL_LIFTED,
                Keys.KEY_TCP_MODE,
                Keys.KEY_TCP_PORT,
                Keys.KEY_AUTO_DISABLE_USB_DEBUGGING,
                Keys.KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START,
                Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING,
                Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START,
                Keys.KEY_RINGER_LOCK,
                Keys.KEY_RINGER_LOCK_MODE,
                Keys.KEY_LIGHT_THEME,
                Keys.KEY_NIGHT_MODE,
                Keys.KEY_BLACK_NIGHT_THEME,
                Keys.KEY_AMOLED_BACKGROUND_ONLY,
                Keys.KEY_ACCENT_COLOR,
                Keys.KEY_PALETTE_STYLE,
                Keys.KEY_HIGH_CONTRAST,
                Keys.KEY_USE_SYSTEM_COLOR,
                Keys.KEY_ALWAYS_SHOW_NAVIGATION_BAR,
                Keys.KEY_SHOW_SCROLL_TO_TOP,
                Keys.KEY_SECURE_QUICK_TILES,
                Keys.KEY_REQUIRE_GRANT_AUTHENTICATION,
                Keys.KEY_UPDATE_MODE,
                Keys.KEY_LAST_NOTIFIED_UPDATE,
                Keys.KEY_LEGACY_PAIRING,
                Keys.KEY_MANUALLY_STOPPED,
                Keys.KEY_STOP_MARK,
                Keys.KEY_LAST_STOP_SEEN,
                Keys.KEY_LAST_ADB_TRANSPORT,
                Keys.KEY_LAST_ADB_PORT,
                Keys.KEY_LAST_ADB_PORT_BOOT,
                Keys.KEY_START_METHOD,
                Keys.KEY_ROOT_DROP,
                Keys.KEY_ROOT_WORKED,
                Keys.KEY_LAST_SERVER,
                Keys.KEY_STARTED_WITH_ROOT,
                Keys.KEY_ROOT_NOT_GIVEN,
                Keys.KEY_WAIT_FOR_WIFI,
                Keys.KEY_FORCE_WIRELESS_DEBUGGING,
                Keys.KEY_PERSIST_ADB_PORT,
                Keys.KEY_PERSIST_ADB_PORT_AUTO,
                Keys.KEY_PERSIST_ADB_PORT_DECLINED,
                Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD,
                Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD,
                Keys.KEY_AUTOMATION_ENABLED,
                Keys.KEY_AUTOMATION_ALLOWLIST,
                Keys.KEY_SETUP_DONE,
                Keys.KEY_HANDED_OVER_BY,
            ),
        )
        assertEquals("settings", ShizukuSettings.NAME)
    }

    @Test
    fun `each stored method reads back as itself`() {
        StartMethod.entries.forEach {
            withStored(Keys.KEY_START_METHOD to it.stored)
            assertEquals(it, ShizukuSettings.getStartMethod())
        }
    }

    @Test
    fun `a retired method reads as wireless and is stored so`() {
        listOf(2, 3).forEach {
            withStored(Keys.KEY_START_METHOD to it)
            assertEquals(StartMethod.WIRELESS, ShizukuSettings.getStartMethod())
            assertEquals(0, stored.values[Keys.KEY_START_METHOD])
        }
    }

    @Test
    fun `a fresh install starts over loopback, stored as 4`() {
        withStored()
        assertEquals(StartMethod.LOOPBACK, ShizukuSettings.getStartMethod())
        assertEquals(4, stored.values[Keys.KEY_START_METHOD])
    }

    @Test
    fun `forced wireless debugging carries over as loopback, once`() {
        withStored(Keys.KEY_FORCE_WIRELESS_DEBUGGING to true, Keys.KEY_START_METHOD to 0)
        assertEquals(StartMethod.LOOPBACK, ShizukuSettings.getStartMethod())
        assertEquals(4, stored.values[Keys.KEY_START_METHOD])
        assertFalse(Keys.KEY_FORCE_WIRELESS_DEBUGGING in stored.values)
    }

    @Test
    fun `forced wireless debugging leaves a USB choice alone`() {
        withStored(Keys.KEY_FORCE_WIRELESS_DEBUGGING to true, Keys.KEY_START_METHOD to 1)
        assertEquals(StartMethod.USB, ShizukuSettings.getStartMethod())
    }

    @Test
    fun `the transport and the TCP port keep their stored formats`() {
        withStored(Keys.KEY_LAST_ADB_TRANSPORT to 2, Keys.KEY_TCP_PORT to "5555")
        assertEquals(ShizukuSettings.AdbTransport.TCP, ShizukuSettings.getLastAdbTransport())
        assertEquals(5555, ShizukuSettings.getTcpPort())
        ShizukuSettings.setLastAdbTransport(ShizukuSettings.AdbTransport.TLS)
        ShizukuSettings.setTcpPort(1234)
        assertEquals(1, stored.values[Keys.KEY_LAST_ADB_TRANSPORT])
        assertEquals("1234", stored.values[Keys.KEY_TCP_PORT])
        withStored(Keys.KEY_TCP_PORT to "not a port")
        assertEquals(ShizukuSettings.DEFAULT_TCP_PORT, ShizukuSettings.getTcpPort())
    }

    @Test
    fun `checking for updates is stored as the update mode int`() {
        withStored()
        ShizukuSettings.setCheckForUpdatesEnabled(false)
        assertEquals(0, stored.values[Keys.KEY_UPDATE_MODE])
        ShizukuSettings.setCheckForUpdatesEnabled(true)
        assertEquals(1, stored.values[Keys.KEY_UPDATE_MODE])
    }

    @Test
    fun `what ran last is known after this app was ended, and one that was gone at once says nothing`() {
        withStored()
        assertEquals(ServerKind.NOT_RUNNING, ShizukuSettings.getLastServer())
        ShizukuSettings.noteServerRan(ServerKind.ROOT)
        ShizukuSettings.noteServerRan(ServerKind.NOT_RUNNING)
        withStored()
        assertEquals(ServerKind.ROOT, ShizukuSettings.getLastServer())
        ShizukuSettings.noteServerRan(ServerKind.ADB)
        assertEquals(ServerKind.ADB, ShizukuSettings.getLastServer())
    }

    @Test
    fun `developer options hiding preference exposes unset, enabled, and disabled states`() {
        withStored()
        assertEquals(DeveloperOptionsPreference.UNSET, ShizukuSettings.getDeveloperOptionsHidingPreference())
        withStored(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS to true)
        assertEquals(DeveloperOptionsPreference.ENABLED, ShizukuSettings.getDeveloperOptionsHidingPreference())
        withStored(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS to false)
        assertEquals(DeveloperOptionsPreference.DISABLED, ShizukuSettings.getDeveloperOptionsHidingPreference())
    }
}

/** Preferences in a map; an edit lands when it is applied or committed, and tells of the keys that it changed. */
internal class FakePreferences : SharedPreferences {
    val values = mutableMapOf<String, Any>()
    val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): Map<String, *> = values.toMap()

    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST") // Only sets of strings are ever put under a string-set key.
    override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
        values[key] as? Set<String> ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        listeners += checkNotNull(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        listeners -= checkNotNull(listener)
    }

    private inner class Editor : SharedPreferences.Editor {
        private val puts = mutableMapOf<String, Any?>()

        private fun put(key: String?, value: Any?) = apply { puts[checkNotNull(key)] = value }

        override fun putString(key: String?, value: String?) = put(key, value)

        override fun putStringSet(key: String?, values: Set<String>?) = put(key, values)

        override fun putInt(key: String?, value: Int) = put(key, value)

        override fun putLong(key: String?, value: Long) = put(key, value)

        override fun putFloat(key: String?, value: Float) = put(key, value)

        override fun putBoolean(key: String?, value: Boolean) = put(key, value)

        override fun remove(key: String?) = put(key, null)

        override fun clear() = apply { values.keys.forEach { puts[it] = null } }

        override fun commit(): Boolean {
            val changed = puts.filter { (key, value) -> values[key] != value }.keys
            puts.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            puts.clear()
            changed.forEach { key -> listeners.forEach { it.onSharedPreferenceChanged(this@FakePreferences, key) } }
            return true
        }

        override fun apply() {
            val _ = commit()
        }
    }
}
