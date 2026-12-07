package moe.shizuku.manager.start

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

fun Context.hasWriteSecureSettings(): Boolean =
    checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

/** Directly, or through the server: some shells cannot `pm grant` at all (#151). */
fun Context.canWriteSecureSettings(): Boolean = hasWriteSecureSettings() || Shizuku.pingBinder()

/**
 * Wireless starts with the toggle definitely off. Android 17 QPR3 redacts it, and unknown goes ahead: the start's
 * timeout reports the permission (#224).
 */
fun Context.needsWriteSecureSettingsFor(@ShizukuSettings.StartMethod startMethod: Int): Boolean =
    (startMethod == ShizukuSettings.StartMethod.WIRELESS || startMethod == ShizukuSettings.StartMethod.LOOPBACK) &&
        EnvironmentUtils.wirelessDebuggingState() == DebugSwitchState.OFF

/** Only ADB can grant it, and the server is ADB. At most once per install. */
fun grantWriteSecureSettingsIfNeeded() = grantThroughServerIfNeeded(WRITE_SECURE_SETTINGS)

/** Without the permission the provider throws; a denied nudge just fails. */
fun Context.writeGlobalSetting(key: String, value: Int): Boolean =
    writeGlobal(key, value.toString()) { Settings.Global.putInt(contentResolver, key, value) }

fun Context.writeGlobalLongSetting(key: String, value: Long): Boolean =
    writeGlobal(key, value.toString()) { Settings.Global.putLong(contentResolver, key, value) }

/**
 * Read back, except where Android 17 redacts the setting: there no SecurityException is the evidence. No shell write on
 * the main thread: a stuck server would be an ANR.
 */
private fun Context.writeGlobal(key: String, value: String, direct: () -> Unit): Boolean {
    val directWritten = runCatching { direct() }.isSuccess
    val redacted = EnvironmentUtils.isDebugSwitchReadRedacted(key)
    return when {
        if (redacted) directWritten else readGlobalSetting(key) == value -> true
        Looper.myLooper() == Looper.getMainLooper() -> {
            Diag.warn(
                AppConstants.TAG,
                "Could not write the $key setting, and the shell fallback cannot run on the main thread",
            )
            false
        }
        redacted -> writeRedactedThroughShell(key, value)
        else -> writeThroughShell(key, value)
    }
}

/** The marker is needed because `settings put` prints nothing on success, and the value cannot be read back. */
private fun writeRedactedThroughShell(key: String, value: String): Boolean {
    val written =
        runCatching { runShellCommand("settings put global $key $value && echo ok") }.getOrNull()?.trim() == "ok"
    if (!written) Diag.warn(AppConstants.TAG, "Could not write the $key setting (WRITE_SECURE_SETTINGS missing?)")
    return written
}

private fun Context.writeThroughShell(key: String, value: String): Boolean {
    runCatching { runShellCommand("settings put global $key $value") }
    val written = readGlobalSetting(key) == value
    if (!written) Diag.warn(AppConstants.TAG, "Could not write the $key setting (WRITE_SECURE_SETTINGS missing?)")
    return written
}

private fun Context.readGlobalSetting(key: String): String? =
    runCatching { Settings.Global.getString(contentResolver, key) }.getOrNull()
