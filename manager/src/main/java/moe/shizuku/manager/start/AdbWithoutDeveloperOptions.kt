package moe.shizuku.manager.start

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.EnvironmentUtils

/** Developer options' own master switch. */
private const val DEVELOPMENT_SETTINGS_ENABLED = "development_settings_enabled"

/** Wireless debugging's toggle, which Developer options drags down with it. */
private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

/**
 * Turns Developer options off and keeps the ADB toggle(s) needed by the configured start method.
 *
 * Apps that refuse to run on a device with Developer options on check that one flag (and often
 * [Settings.Global.ADB_ENABLED] too), so a Wireless start leaves USB debugging untouched rather than forcing it on, and
 * a USB start leaves wireless debugging untouched.
 *
 * Returns false when the writes were refused, which in practice means this app has no WRITE_SECURE_SETTINGS yet (the
 * permissions page says how to give it one).
 */
fun applyAdbWithoutDeveloperOptions(context: Context): Boolean {
    val transports =
        StartConfigPolicy.requiredActiveTransports(
            StartConfigPolicy.Config(
                method = StartConfigPolicy.TransportMethod.of(ShizukuSettings.getStartMethod()),
                tcpMode = ShizukuSettings.getTcpMode(),
            )
        )

    // Only switches that are on are kept on: writing one on that was off restarts adbd, and a server started a moment
    // ago dies with it. Android 17 hides both, and there they count as on, so they are written as they always were.
    val usbOn = EnvironmentUtils.usbDebuggingState().mayBeOn
    val wirelessOn = EnvironmentUtils.wirelessDebuggingState().mayBeOn

    // The flag first: turning it off from here does not clear the ADB settings, but if some
    // system build does clear them, the writes below still land after it.
    val developerOptionsOff = context.writeGlobalSetting(DEVELOPMENT_SETTINGS_ENABLED, 0)
    val adb = !(transports.keepUsb && usbOn) || context.writeGlobalSetting(Settings.Global.ADB_ENABLED, 1)
    val wireless = !(transports.keepWireless && wirelessOn) || context.writeGlobalSetting(ADB_WIFI_ENABLED, 1)

    if (!developerOptionsOff || !adb || !wireless) {
        val setting =
            when {
                !developerOptionsOff -> DEVELOPMENT_SETTINGS_ENABLED
                !adb -> Settings.Global.ADB_ENABLED
                else -> ADB_WIFI_ENABLED
            }
        Log.event(SettingsWrite(ADB_WITHOUT_DEVELOPER_OPTIONS_FAILED, setting))
        return false
    }
    return true
}

/**
 * Puts Developer options back the way it was before the setting was switched on.
 *
 * Returns false when the write was refused. The permission can be gone since the setting was switched on - an install
 * under a new signing key loses it - so the caller has to know whether Developer options are really back rather than
 * assume the write landed.
 */
fun restoreDeveloperOptions(context: Context): Boolean = context.writeGlobalSetting(DEVELOPMENT_SETTINGS_ENABLED, 1)

/** Turns the setting on or off, and tells the user when Android refuses. */
internal suspend fun changeAdbWithoutDeveloperOptions(context: Context, enable: Boolean) {
    val applied =
        switchAndRemember(
            enable,
            write = { if (it) applyAdbWithoutDeveloperOptions(context) else restoreDeveloperOptions(context) },
            remember = { ShizukuSettings.setAdbWithoutDeveloperOptions(context, it) },
        )
    if (!applied) {
        val refusal =
            if (context.hasWriteSecureSettings()) R.string.settings_adb_without_developer_options_refused
            else R.string.settings_adb_without_developer_options_failed
        Toast.makeText(context, context.getString(refusal), Toast.LENGTH_LONG).show()
    }
}

/**
 * Off the main thread, where a write may go through the server or root. A refused [write] leaves the setting as the
 * device is; both are done in one go, as the screen that asked may close meanwhile.
 */
internal suspend fun switchAndRemember(
    wanted: Boolean,
    write: (Boolean) -> Boolean,
    remember: (Boolean) -> Unit,
): Boolean =
    withContext(Dispatchers.IO) { write(wanted).also { applied -> remember(if (applied) wanted else !wanted) } }

/**
 * Whether Developer options is currently available at all.
 *
 * The screens this app sends people to for ADB wireless debugging, its own pairing tutorial live under Developer
 * options, so while our setting hides it those actions would open nothing.
 *
 * The only hiding this app knows the reason for is its own setting, so that is what is asked first: with "ADB without
 * Developer options" off, Developer options were not turned off by us, and a 0 read from the setting is either the
 * user's own choice or the value Android 17 (SDK 37) redacts for third-party apps. Since Android 17 QPR1 redacts
 * `development_settings_enabled` the way it redacts `ADB_ENABLED`, believing it was what made a start that failed for
 * some other reason put "Developer options is off because ADB without Developer options is enabled" on the home card
 * and offer to turn off a setting nobody had switched on.
 */
fun Context.isDeveloperOptionsEnabled(): Boolean =
    !ShizukuSettings.getAdbWithoutDeveloperOptions() &&
        (Settings.Global.getInt(contentResolver, DEVELOPMENT_SETTINGS_ENABLED, 1) != 0 ||
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN)

/**
 * Re-applies the setting after a reboot, when the system has cleared the ADB toggles but left Developer options off.
 * Called from the boot receiver.
 */
fun reapplyAdbWithoutDeveloperOptionsIfEnabled(context: Context) {
    if (!BackgroundPart.DEBUG_SWITCHES.mayRunNow() || !ShizukuSettings.getAdbWithoutDeveloperOptions()) return
    applyAdbWithoutDeveloperOptions(context)
}
