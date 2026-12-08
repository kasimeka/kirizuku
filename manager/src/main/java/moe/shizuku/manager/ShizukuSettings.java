package moe.shizuku.manager;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import java.lang.annotation.Retention;
import moe.shizuku.manager.service.WatchdogService;
import moe.shizuku.manager.receiver.BootCompleteReceiver;
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver;
import moe.shizuku.manager.utils.Token;
import moe.shizuku.manager.utils.EmptySharedPreferencesImpl;
import moe.shizuku.manager.utils.EnvironmentUtils;
import static java.lang.annotation.RetentionPolicy.SOURCE;

public class ShizukuSettings {

    public static final String NAME = "settings";
    public static class Keys {
        public static final String KEY_START_ON_BOOT = "start_on_boot";
        public static final String KEY_ADB_WITHOUT_DEVELOPER_OPTIONS = "adb_without_developer_options";
        public static final String KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START = "adb_without_developer_options_after_start";
        public static final String KEY_WATCHDOG = "watchdog";
        public static final String KEY_SERVER_RAN_SINCE_BOOT = "server_ran_since_boot";
        public static final String KEY_SERVER_EVER_RAN = "server_ever_ran";
        public static final String KEY_BOOT_COUNT = "boot_count";
        public static final String KEY_TCP_MODE = "tcp_mode";
        public static final String KEY_TCP_PORT = "tcp_port";
        public static final String KEY_AUTO_DISABLE_USB_DEBUGGING = "auto_disable_usb_debugging";
        public static final String KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START = "auto_disable_usb_debugging_after_start";
        public static final String KEY_AUTO_DISABLE_WIRELESS_DEBUGGING = "auto_disable_wireless_debugging";
        public static final String KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START = "auto_disable_wireless_debugging_after_start";
        public static final String KEY_RINGER_LOCK = "ringer_lock";
        public static final String KEY_RINGER_LOCK_MODE = "ringer_lock_mode";
        public static final String KEY_LIGHT_THEME = "light_theme";
        public static final String KEY_NIGHT_MODE = "night_mode";
        public static final String KEY_BLACK_NIGHT_THEME = "black_night_theme";

        /** Black only the page behind the content, leaving cards and dialogs on dark grey. */
        public static final String KEY_AMOLED_BACKGROUND_ONLY = "amoled_background_only";

        /** #RRGGBB seed for the non-system palette. */
        public static final String KEY_ACCENT_COLOR = "accent_color";

        /** The material-kolor palette style. */
        public static final String KEY_PALETTE_STYLE = "palette_style";
        public static final String KEY_HIGH_CONTRAST = "high_contrast";
        public static final String KEY_USE_SYSTEM_COLOR = "use_system_color";
        public static final String KEY_ALWAYS_SHOW_NAVIGATION_BAR = "always_show_navigation_bar";
        public static final String KEY_SHOW_SCROLL_TO_TOP = "show_scroll_to_top";
        public static final String KEY_SECURE_QUICK_TILES = "secure_quick_tiles";
        public static final String KEY_REQUIRE_GRANT_AUTHENTICATION = "require_grant_authentication";
        public static final String KEY_UPDATE_MODE = "update_mode";
        public static final String KEY_LAST_NOTIFIED_UPDATE = "last_notified_update";
        public static final String KEY_LEGACY_PAIRING = "legacy_pairing";
        public static final String KEY_MANUALLY_STOPPED = "manually_stopped";
        public static final String KEY_LAST_ADB_TRANSPORT = "last_adb_transport";
        public static final String KEY_LAST_ADB_PORT = "last_adb_port";
        public static final String KEY_LAST_ADB_PORT_BOOT = "last_adb_port_boot";
        public static final String KEY_START_METHOD = "start_method";
        public static final String KEY_WAIT_FOR_WIFI = "wait_for_wifi";

        /** Replaced by the Loopback start method; read once, to carry it over. */
        private static final String KEY_FORCE_WIRELESS_DEBUGGING = "force_wireless_debugging";
        public static final String KEY_PERSIST_ADB_PORT = "persist_adb_port";
        public static final String KEY_PERSIST_ADB_PORT_AUTO = "persist_adb_port_auto";
        public static final String KEY_PERSIST_ADB_PORT_DECLINED = "persist_adb_port_declined";
        public static final String KEY_PERSIST_ADB_PORT_REFUSED_BUILD = "persist_adb_port_refused_build";
        public static final String KEY_HOTSPOT_DISPLACES_WIFI_BUILD = "hotspot_displaces_wifi_build";
        public static final String KEY_REQUIRE_INTENT_TOKEN = "require_intent_token";
        public static final String KEY_SETUP_DONE = "setup_done";
    }

    public static class UpdateMode {
        public static final int OFF = 0;
        public static final int ON = 1;
    }

    private static SharedPreferences sPreferences;

    private ShizukuSettings() {}

    @NonNull
    public static SharedPreferences getPreferences() {
        return sPreferences;
    }

    private static boolean bool(String key, boolean def) {
        return getPreferences().getBoolean(key, def);
    }

    private static void put(String key, boolean value) {
        getPreferences().edit().putBoolean(key, value).apply();
    }

    private static void put(String key, int value) {
        getPreferences().edit().putInt(key, value).apply();
    }

    private static void put(String key, @Nullable String value) {
        getPreferences().edit().putString(key, value).apply();
    }

    @NonNull
    private static Context getSettingsStorageContext(@NonNull Context context) {
        return new ContextWrapper(context.createDeviceProtectedStorageContext()) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                try {
                    return super.getSharedPreferences(name, mode);
                } catch (IllegalStateException e) {
                    // Credential encrypted storage is unavailable until the user unlocks.
                    return new EmptySharedPreferencesImpl();
                }
            }
        };
    }

    public static void initialize(@NonNull Context context) {
        if (sPreferences == null) {
            sPreferences = getSettingsStorageContext(context)
                .getSharedPreferences(NAME, Context.MODE_PRIVATE);
        }
    }

    /**
     * Skipping counts as seen. Installs that predate the setup are decided on first read: only a fresh install still has
     * its update time equal to its install time.
     */
    public static boolean isSetupDone(@NonNull Context context) {
        SharedPreferences prefs = getPreferences();
        if (prefs.contains(Keys.KEY_SETUP_DONE)) {
            return prefs.getBoolean(Keys.KEY_SETUP_DONE, true);
        }

        boolean freshInstall = true;
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            // A minute of slack, for a package manager that stamps the two fields in two calls.
            freshInstall = info.lastUpdateTime - info.firstInstallTime < 60_000L;
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        put(Keys.KEY_SETUP_DONE, !freshInstall);
        return !freshInstall;
    }

    public static void setSetupDone() {
        put(Keys.KEY_SETUP_DONE, true);
    }

    /** What every start follows (button, boot, watchdog, intents), rather than whichever method worked last. */
    @IntDef({
        StartMethod.WIRELESS,
        StartMethod.USB,
        StartMethod.LOOPBACK,
    })
    @Retention(SOURCE)
    public @interface StartMethod {
        int WIRELESS = 0;
        int USB = 1;

        /** Wireless debugging without a network, requested until it stays on. Rests on a platform bug an update can fix. */
        int LOOPBACK = 4;
    }

    @StartMethod
    public static int getStartMethod() {
        SharedPreferences prefs = getPreferences();
        if (prefs.contains(Keys.KEY_FORCE_WIRELESS_DEBUGGING)) {
            if (prefs.getBoolean(Keys.KEY_FORCE_WIRELESS_DEBUGGING, false)
                    && prefs.getInt(Keys.KEY_START_METHOD, StartMethod.WIRELESS) == StartMethod.WIRELESS) {
                put(Keys.KEY_START_METHOD, StartMethod.LOOPBACK);
            }
            prefs.edit().remove(Keys.KEY_FORCE_WIRELESS_DEBUGGING).apply();
        }
        if (prefs.contains(Keys.KEY_START_METHOD)) {
            int method = prefs.getInt(Keys.KEY_START_METHOD, StartMethod.WIRELESS);
            // 2 and 3 are the retired System and Root start methods.
            if (method != StartMethod.WIRELESS
                    && method != StartMethod.USB
                    && method != StartMethod.LOOPBACK) {
                method = StartMethod.WIRELESS;
                put(Keys.KEY_START_METHOD, method);
            }
            return method;
        }

        @StartMethod int method = StartMethod.LOOPBACK;
        put(Keys.KEY_START_METHOD, method);
        return method;
    }

    public static boolean startsOverLoopback() {
        return getStartMethod() == StartMethod.LOOPBACK;
    }

    public static void setStartMethod(@StartMethod int method) {
        put(Keys.KEY_START_METHOD, method);
    }

    public static boolean getAutoDisableUsbDebugging() {
        return bool(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING, true);
    }

    public static boolean getAutoDisableUsbDebuggingAfterStart() {
        return bool(Keys.KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START, true);
    }

    /** Opt-in: wireless debugging left on is what lets Shizuku restart with no Wi-Fi and USB debugging off. */
    public static boolean getAutoDisableWirelessDebugging() {
        return bool(Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING, false);
    }

    public static boolean getAutoDisableWirelessDebuggingAfterStart() {
        return bool(Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START, false);
    }

    public static boolean getRingerLock() {
        return bool(Keys.KEY_RINGER_LOCK, false);
    }

    public static void setRingerLock(boolean enable) {
        put(Keys.KEY_RINGER_LOCK, enable);
    }

    /** -1 when the watch is not holding one. */
    public static int getRingerLockMode() {
        return getPreferences().getInt(Keys.KEY_RINGER_LOCK_MODE, -1);
    }

    public static void setRingerLockMode(int mode) {
        put(Keys.KEY_RINGER_LOCK_MODE, mode);
    }

    @NonNull
    public static String getLastPromptedVersion() {
        return getPreferences().getString("lastPromptedVersion", "");
    }

    public static void setLastPromptedVersion(@NonNull String version) {
        put("lastPromptedVersion", version);
    }

    @NonNull
    public static String getLastNotifiedUpdate() {
        return getPreferences().getString(Keys.KEY_LAST_NOTIFIED_UPDATE, "");
    }

    public static void setLastNotifiedUpdate(@NonNull String version) {
        put(Keys.KEY_LAST_NOTIFIED_UPDATE, version);
    }

    /** Off lets any app start and stop Shizuku; it exists for one Tasker task driving many devices. */
    public static boolean getRequireIntentToken() {
        return bool(Keys.KEY_REQUIRE_INTENT_TOKEN, true);
    }

    public static void setRequireIntentToken(boolean require) {
        put(Keys.KEY_REQUIRE_INTENT_TOKEN, require);
    }

    @NonNull
    public static String getAuthToken() {
        String authToken = getPreferences().getString("auth_token", null);
        return authToken == null || authToken.isEmpty() ? generateAuthToken() : authToken;
    }

    @NonNull
    public static String generateAuthToken() {
        String token = Token.generateToken();
        put("auth_token", token);
        return token;
    }

    /** The stored setting, not the receiver's state: the receiver is shared with ADB without Developer options. */
    public static boolean getStartOnBoot() {
        return bool(Keys.KEY_START_ON_BOOT, true);
    }

    /** The setting, held back until a start has worked once: on by default, before pairing it could only fail. */
    public static boolean startsOnBoot() {
        return getStartOnBoot() && getServerEverRan();
    }

    /** An install from before this was recorded has a remembered port only if a start reached the server. */
    public static boolean getServerEverRan() {
        return bool(Keys.KEY_SERVER_EVER_RAN, getLastAdbPort() > 0);
    }

    public static void setStartOnBoot(@NonNull Context context, boolean enable) {
        put(Keys.KEY_START_ON_BOOT, enable);
        updateBootReceiver(context);
    }

    /** Off until the first start ({@link #adbWithoutDeveloperOptionsUnset}): on, it blocks the pairing screens. */
    public static boolean getAdbWithoutDeveloperOptions() {
        return bool(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS, false);
    }

    /** Never set either way: the first start turns it on. */
    public static boolean adbWithoutDeveloperOptionsUnset() {
        return !getPreferences().contains(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS);
    }

    public static boolean getAdbWithoutDeveloperOptionsAfterStart() {
        return bool(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START, true);
    }

    public static void setAdbWithoutDeveloperOptions(@NonNull Context context, boolean enable) {
        put(Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS, enable);
        updateBootReceiver(context);
    }

    /** The boot receiver puts the ADB settings back after a reboot too, so either setting needs it. */
    public static void updateBootReceiver(@NonNull Context context) {
        boolean needed = getStartOnBoot() || getAdbWithoutDeveloperOptions();
        ComponentName bootCompleteReceiver = new ComponentName(context.getPackageName(), BootCompleteReceiver.class.getName());
        context.getPackageManager().setComponentEnabledSetting(
            bootCompleteReceiver,
            needed ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        );
    }

    public static boolean getWatchdog() {
        return bool(Keys.KEY_WATCHDOG, true);
    }

    /** The last stop was the user's. Cleared by any start request and by a confirmed RUNNING. */
    public static boolean getManuallyStopped() {
        return bool(Keys.KEY_MANUALLY_STOPPED, false);
    }

    public static void setManuallyStopped(boolean stopped) {
        put(Keys.KEY_MANUALLY_STOPPED, stopped);
    }

    /** Tells a server that died from one never started this boot, which with start on boot off is not an outage. */
    public static boolean getServerRanSinceBoot() {
        return bool(Keys.KEY_SERVER_RAN_SINCE_BOOT, false);
    }

    public static void setServerRanSinceBoot(boolean ran) {
        put(Keys.KEY_SERVER_RAN_SINCE_BOOT, ran);
        if (ran) put(Keys.KEY_SERVER_EVER_RAN, true);
    }

    public static boolean isWatchdogStartAllowed() {
        return startsOnBoot() || getServerRanSinceBoot();
    }

    /** BOOT_COUNT needs no clock, and WorkManager starts the app at boot even with the boot receiver disabled. */
    public static void noteBootIfNeeded(@NonNull Context context) {
        int bootCount = Settings.Global.getInt(
                context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (bootCount <= 0) return;

        int stored = getPreferences().getInt(Keys.KEY_BOOT_COUNT, -1);
        if (bootCount == stored) return;

        getPreferences().edit()
                .putInt(Keys.KEY_BOOT_COUNT, bootCount)
                .putBoolean(Keys.KEY_SERVER_RAN_SINCE_BOOT, false)
                .apply();
    }

    public static final int ADB_TRANSPORT_UNKNOWN = 0;
    public static final int ADB_TRANSPORT_TLS = 1;
    public static final int ADB_TRANSPORT_TCP = 2;

    public static int getLastAdbTransport() {
        return getPreferences().getInt(Keys.KEY_LAST_ADB_TRANSPORT, ADB_TRANSPORT_UNKNOWN);
    }

    public static void setLastAdbTransport(int transport) {
        put(Keys.KEY_LAST_ADB_TRANSPORT, transport);
    }

    /** -1 when none recorded. A hint, probed before use: wireless ports are random per boot. */
    public static int getLastAdbPort() {
        return getPreferences().getInt(Keys.KEY_LAST_ADB_PORT, -1);
    }

    public static void setLastAdbPort(int port) {
        put(Keys.KEY_LAST_ADB_PORT, port);
    }

    /** The boot count when {@link #getLastAdbPort()} was recorded, or -1. */
    public static int getLastAdbPortBoot() {
        return getPreferences().getInt(Keys.KEY_LAST_ADB_PORT_BOOT, -1);
    }

    public static void setLastAdbPortBoot(int bootCount) {
        put(Keys.KEY_LAST_ADB_PORT_BOOT, bootCount);
    }

    /** Unattended restarts wait for unmetered Wi-Fi; user-initiated starts never do. */
    public static boolean getWaitForWifi() {
        return bool(Keys.KEY_WAIT_FOR_WIFI, true);
    }

    public static void setWaitForWifi(boolean enable) {
        put(Keys.KEY_WAIT_FOR_WIFI, enable);
    }

    /** persist.adb.tcp.port is in adbd's SELinux context, so only some devices let the shell write it. */
    public static boolean getPersistAdbPort() {
        return bool(Keys.KEY_PERSIST_ADB_PORT, false);
    }

    public static void setPersistAdbPort(boolean enable) {
        put(Keys.KEY_PERSIST_ADB_PORT, enable);
    }

    /** Written by the no-network fallback, which may then take it back. */
    public static boolean getPersistAdbPortAuto() {
        return bool(Keys.KEY_PERSIST_ADB_PORT_AUTO, false);
    }

    public static void setPersistAdbPortAuto(boolean auto) {
        put(Keys.KEY_PERSIST_ADB_PORT_AUTO, auto);
    }

    public static boolean getPersistAdbPortDeclined() {
        return bool(Keys.KEY_PERSIST_ADB_PORT_DECLINED, false);
    }

    public static void setPersistAdbPortDeclined(boolean declined) {
        put(Keys.KEY_PERSIST_ADB_PORT_DECLINED, declined);
    }

    /** Per build fingerprint, so an OTA that may change the policy gets asked again. */
    @Nullable
    public static String getPersistAdbPortRefusedBuild() {
        return getPreferences().getString(Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD, null);
    }

    public static void setPersistAdbPortRefusedBuild(@Nullable String fingerprint) {
        put(Keys.KEY_PERSIST_ADB_PORT_REFUSED_BUILD, fingerprint);
    }

    /** What was seen wins over what the platform claims its radio can do. */
    @Nullable
    public static String getHotspotDisplacesWifiBuild() {
        return getPreferences().getString(Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD, null);
    }

    public static void setHotspotDisplacesWifiBuild(@Nullable String fingerprint) {
        put(Keys.KEY_HOTSPOT_DISPLACES_WIFI_BUILD, fingerprint);
    }

    public static void setWatchdog(@NonNull Context context, boolean enable) {
        if (enable) {
            WatchdogService.start(context);
        } else {
            WatchdogService.stop(context);
        }
        put(Keys.KEY_WATCHDOG, enable);
        // After the preference, which schedule() reads to decide whether the alarm should exist.
        if (enable) {
            WatchdogAlarmReceiver.schedule(context);
        } else {
            WatchdogAlarmReceiver.cancel(context);
        }
    }

    public static boolean getTcpMode() {
        return bool(Keys.KEY_TCP_MODE, false);
    }

    public static void setTcpMode(boolean enable) {
        put(Keys.KEY_TCP_MODE, enable);
    }

    public static final int DEFAULT_TCP_PORT = 54321;

    public static int getTcpPort() {
        try {
            return Integer.parseInt(
                    getPreferences().getString(Keys.KEY_TCP_PORT, String.valueOf(DEFAULT_TCP_PORT)));
        } catch (NumberFormatException e) {
            return DEFAULT_TCP_PORT;
        }
    }

    public static void setTcpPort(@Nullable Integer port) {
        if (port != null) {
            put(Keys.KEY_TCP_PORT, Integer.toString(port));
        } else {
            getPreferences().edit().remove(Keys.KEY_TCP_PORT).apply();
        }
    }

    public static boolean getLegacyPairing() {
        return bool(Keys.KEY_LEGACY_PAIRING, false);
    }

    @AppCompatDelegate.NightMode
    public static int getNightMode() {
        int defValue = EnvironmentUtils.isWatch()
                ? AppCompatDelegate.MODE_NIGHT_YES
                : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        return getPreferences().getInt(Keys.KEY_NIGHT_MODE, defValue);
    }

    public static boolean getAlwaysShowNavigationBar() {
        return bool(Keys.KEY_ALWAYS_SHOW_NAVIGATION_BAR, false);
    }

    public static void setAlwaysShowNavigationBar(boolean enable) {
        put(Keys.KEY_ALWAYS_SHOW_NAVIGATION_BAR, enable);
    }

    public static boolean getShowScrollToTop() {
        return bool(Keys.KEY_SHOW_SCROLL_TO_TOP, true);
    }

    public static void setShowScrollToTop(boolean enable) {
        put(Keys.KEY_SHOW_SCROLL_TO_TOP, enable);
    }

    /** Only changes are refused while locked; the tiles still show their state. */
    public static boolean getSecureQuickTiles() {
        return bool(Keys.KEY_SECURE_QUICK_TILES, false);
    }

    public static void setSecureQuickTiles(boolean enable) {
        put(Keys.KEY_SECURE_QUICK_TILES, enable);
    }

    /** Revoking never asks. */
    public static boolean getRequireGrantAuthentication() {
        return bool(Keys.KEY_REQUIRE_GRANT_AUTHENTICATION, false);
    }

    public static void setRequireGrantAuthentication(boolean enable) {
        put(Keys.KEY_REQUIRE_GRANT_AUTHENTICATION, enable);
    }

    public static boolean isCheckForUpdatesEnabled() {
        return getPreferences().getInt(Keys.KEY_UPDATE_MODE, UpdateMode.ON) != UpdateMode.OFF;
    }

    public static void setCheckForUpdatesEnabled(boolean enable) {
        put(Keys.KEY_UPDATE_MODE, enable ? UpdateMode.ON : UpdateMode.OFF);
    }
}
