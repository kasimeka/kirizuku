package moe.shizuku.manager.utils

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemProperties
import android.provider.Settings
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings

private val appContext = ShizukuApplication.appContext

private const val DEVELOPMENT_SETTINGS_ENABLED = "development_settings_enabled"
private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

/** Android 17, the first release that redacts the debug switches. */
private const val SDK_REDACTING_DEBUG_SWITCHES = 37

/** What a platform debugging switch says, including when Android hides it. */
enum class DebugSwitchState {
    ON,
    OFF,
    UNKNOWN,
}

// The one place every slice asks about the platform it runs on; splitting it would only scatter its callers.
@Suppress("TooManyFunctions")
object EnvironmentUtils {

    /** Redacted to 0 for third-party apps on Android 17 (wireless debugging from QPR3). */
    private val REDACTED_DEBUG_SETTINGS =
        setOf(
            Settings.Global.ADB_ENABLED,
            DEVELOPMENT_SETTINGS_ENABLED,
            ADB_WIFI_ENABLED,
        )

    @JvmStatic
    fun isWatch(): Boolean {
        return (appContext.getSystemService(UiModeManager::class.java).currentModeType ==
            Configuration.UI_MODE_TYPE_WATCH)
    }

    @JvmStatic
    fun isTelevision(): Boolean {
        return (appContext.getSystemService(UiModeManager::class.java).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION ||
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
    }

    fun isTlsSupported(): Boolean {
        return !isTelevision() || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }

    fun getAdbTcpPort(): Int {
        var port = SystemProperties.getInt("service.adb.tcp.port", -1)
        if (port == -1) port = SystemProperties.getInt("persist.adb.tcp.port", -1)
        if (port == -1 && isTelevision() && !isTlsSupported()) port = ShizukuSettings.getTcpPort()
        return port
    }

    /** Cleared with adbd and at boot, so current. -1 is "not known": SELinux may make it unreadable. */
    fun getAdbTlsPort(): Int = SystemProperties.getInt("service.adb.tls.port", -1)

    fun getBootCount(): Int = Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)

    /** The platform switch, unlike `isDeveloperOptionsEnabled`. Reads on where Android 17 redacts it. */
    fun isDeveloperOptionsSwitchOn(): Boolean = isDebugSwitchOn(DEVELOPMENT_SETTINGS_ENABLED)

    /** Assumed on where Android 17 redacts it. */
    fun isAdbEnabled(): Boolean = isDebugSwitchOn(Settings.Global.ADB_ENABLED)

    fun wirelessDebuggingState(): DebugSwitchState =
        debugSwitchState(
            ADB_WIFI_ENABLED,
            runCatching {
                    Settings.Global.getInt(appContext.contentResolver, ADB_WIFI_ENABLED, 0) != 0
                }
                .getOrNull(),
            Build.VERSION.SDK_INT,
        )

    /** Unknown counts as on. */
    fun isWirelessDebuggingEnabled(): Boolean = wirelessDebuggingState() != DebugSwitchState.OFF

    internal fun platformDebugSwitchState(
        key: String,
        rawOn: Boolean,
        sdkInt: Int,
    ): DebugSwitchState =
        when {
            rawOn -> DebugSwitchState.ON
            isDebugSwitchReadRedacted(key, sdkInt) -> DebugSwitchState.UNKNOWN
            else -> DebugSwitchState.OFF
        }

    internal fun isDebugSwitchReadRedacted(
        key: String,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean = sdkInt >= SDK_REDACTING_DEBUG_SWITCHES && key in REDACTED_DEBUG_SETTINGS

    private fun debugSwitchState(
        key: String,
        rawOn: Boolean?,
        sdkInt: Int,
    ): DebugSwitchState {
        if (rawOn == null) return DebugSwitchState.UNKNOWN
        return platformDebugSwitchState(key, rawOn, sdkInt)
    }

    private fun isDebugSwitchOn(key: String): Boolean =
        debugSwitchState(
            key,
            runCatching {
                    Settings.Global.getInt(appContext.contentResolver, key, 0) != 0
                }
                .getOrNull(),
            Build.VERSION.SDK_INT,
        ) != DebugSwitchState.OFF

    fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.activeNetwork?.let(cm::getNetworkCapabilities)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ==
            true
    }
}
