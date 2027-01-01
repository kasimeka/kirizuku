package moe.shizuku.manager.start

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.shizuku.Shizuku

fun Context.hasWriteSecureSettings(): Boolean =
    checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

/** Directly, through the server, as some shells cannot `pm grant` at all (#151), or as root. */
fun Context.canWriteSecureSettings(): Boolean =
    hasWriteSecureSettings() || Shizuku.pingBinder() || ShizukuSettings.getRootWorked()

/** Only ADB can grant it, and the server is ADB. At most once per install. */
fun grantWriteSecureSettingsIfNeeded() = grantThroughServerIfNeeded(WRITE_SECURE_SETTINGS)

/** Whether Android has [value] now, as far as it says. Blocking, except on the main thread. */
fun Context.writeGlobalSetting(key: String, value: Int): Boolean = writeGlobal(key, value.toString()).took

fun Context.writeGlobalLongSetting(key: String, value: Long): Boolean = writeGlobal(key, value.toString()).took

internal fun Context.writeGlobal(key: String, value: String): SettingWrite {
    val reads = { readGlobalSetting(key) == value }
    return writeSetting(GLOBAL, key, value, reads.takeUnless { EnvironmentUtils.isDebugSwitchReadRedacted(key) })
        .orLog(key)
}

private fun Context.readGlobalSetting(key: String): String? =
    runCatching { Settings.Global.getString(contentResolver, key) }.getOrNull()
