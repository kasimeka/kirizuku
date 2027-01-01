package moe.shizuku.manager.start

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.DebugSwitchState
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
fun applyAdbWithoutDeveloperOptions(context: Context, environment: AdbEnvironment): Boolean {
    val transports =
        StartConfigPolicy.requiredActiveTransports(
                StartConfigPolicy.Config(
                    method = StartConfigPolicy.TransportMethod.of(ShizukuSettings.getStartMethod()),
                    tcpMode = ShizukuSettings.getTcpMode(),
                )
            )
            .thatAreOn(environment)

    // The flag first: turning it off from here does not clear the ADB settings, but if some
    // system build does clear them, the writes below still land after it.
    val developerOptionsOff = context.writeGlobalSetting(DEVELOPMENT_SETTINGS_ENABLED, 0)
    val adb = !transports.keepUsb || context.writeGlobalSetting(Settings.Global.ADB_ENABLED, 1)
    val wireless = !transports.keepWireless || context.writeGlobalSetting(ADB_WIFI_ENABLED, 1)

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

/** Writing a switch on that was off restarts adbd, and a server started a moment ago dies with it. */
internal fun StartConfigPolicy.RequiredTransports.thatAreOn(environment: AdbEnvironment) =
    StartConfigPolicy.RequiredTransports(
        keepUsb = keepUsb && environment.usbDebugging,
        keepWireless = keepWireless && environment.wirelessDebugging,
    )

/**
 * Puts Developer options back the way it was before the setting was switched on.
 *
 * Returns false when the write was refused. The permission can be gone since the setting was switched on - an install
 * under a new signing key loses it - so the caller has to know whether Developer options are really back rather than
 * assume the write landed.
 */
fun restoreDeveloperOptions(context: Context): Boolean = context.writeGlobalSetting(DEVELOPMENT_SETTINGS_ENABLED, 1)

/** Turns the setting on or off, and tells the user when Android refuses. False then. */
internal suspend fun changeAdbWithoutDeveloperOptions(context: Context, enable: Boolean): Boolean {
    val applied =
        switchAndRemember(
            enable,
            write = {
                if (it) applyAdbWithoutDeveloperOptions(context, context.askedAdbEnvironment())
                else restoreDeveloperOptions(context)
            },
            remember = { ShizukuSettings.setAdbWithoutDeveloperOptions(context, it) },
        )
    if (!applied) {
        val refusal =
            when {
                !enable -> R.string.developer_options_by_hand
                context.hasWriteSecureSettings() -> R.string.settings_adb_without_developer_options_refused
                else -> R.string.settings_adb_without_developer_options_failed
            }
        Toast.makeText(context, context.getString(refusal), Toast.LENGTH_LONG).show()
    }
    return applied
}

/** Where Android refuses, the user is told how, on the page that it starts from. */
internal suspend fun turnDeveloperOptionsOn(context: Context) {
    if (changeAdbWithoutDeveloperOptions(context, enable = false)) return
    val about = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val _ = runCatching { context.startActivity(about) }
}

/**
 * Off the main thread, where a write may go through the server or root. Turning it off is remembered even when the
 * [write] is refused: the user no longer wants Developer options hidden. Both are done in one go, as the screen that
 * asked may close meanwhile.
 */
internal suspend fun switchAndRemember(
    wanted: Boolean,
    write: (Boolean) -> Boolean,
    remember: (Boolean) -> Unit,
): Boolean = withContext(Dispatchers.IO) { write(wanted).also { applied -> remember(applied && wanted) } }

/** Whether the screens under Developer options can be opened: Wireless debugging, and pairing with it. */
enum class DeveloperScreens {
    THERE,

    /** By this app's own setting, so turning that off brings them back. */
    HIDDEN_BY_SETTING,

    /** The user never turned them on, or turned them off. */
    OFF,
}

/** [isHidingThem] is this app's own setting. Where Android hides theirs it says nothing, and they count as there. */
internal fun developerOptions(isHidingThem: Boolean, platform: DebugSwitchState): DeveloperScreens =
    when {
        isHidingThem -> HIDDEN_BY_SETTING
        platform == DebugSwitchState.OFF -> OFF
        else -> THERE
    }

fun developerOptions(): DeveloperScreens =
    developerOptions(ShizukuSettings.getAdbWithoutDeveloperOptions(), EnvironmentUtils.developerOptionsState())

/** What a toast says where a screen under Developer options cannot be opened; null where it can. */
@StringRes
fun DeveloperScreens.whatToDo(): Int? =
    when (this) {
        THERE -> null
        HIDDEN_BY_SETTING -> R.string.toast_developer_options_required
        OFF -> R.string.toast_developer_options_off
    }

/**
 * Re-applies the setting after a reboot, when the system has cleared the ADB toggles but left Developer options off.
 * Called from the boot receiver.
 */
fun reapplyAdbWithoutDeveloperOptionsIfEnabled(context: Context) {
    if (!BackgroundPart.DEBUG_SWITCHES.mayRunNow() || !ShizukuSettings.getAdbWithoutDeveloperOptions()) return
    applyAdbWithoutDeveloperOptions(context, context.askedAdbEnvironment())
}
