package moe.shizuku.manager.start

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.log.SettingsWriteWhat
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.runShellCommand

// Inlined; only asked for where [notificationsAllowed] says the release has it, which lint cannot follow.
@SuppressLint("InlinedApi") const val NOTIFICATIONS_PERMISSION = Manifest.permission.POST_NOTIFICATIONS

fun Context.notificationsAllowed(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasPermission(NOTIFICATIONS_PERMISSION)

/** NEARBY_WIFI_DEVICES on 16, ACCESS_LOCAL_NETWORK on 17; without it the OS shows its own device picker. */
fun localNetworkPermission(): String? =
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN -> Manifest.permission.ACCESS_LOCAL_NETWORK
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA -> Manifest.permission.NEARBY_WIFI_DEVICES
        else -> null
    }

fun Context.hasPermission(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

/** USB only when the TCP port is closed and a wireless connection must be borrowed to open it. */
fun Context.needsLocalNetworkPermissionFor(method: ShizukuSettings.StartMethod): Boolean {
    val permission = localNetworkPermission() ?: return false
    if (hasPermission(permission)) return false
    return when (method) {
        ROOT -> false
        WIRELESS -> true
        LOOPBACK,
        USB -> EnvironmentUtils.getAdbTcpPort() <= 0
    }
}

/** Only meaningful after a denied request: before the first one it answers the same. */
fun Context.isPermissionPermanentlyDenied(permission: String): Boolean {
    if (hasPermission(permission)) return false
    val activity = this as? Activity ?: return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

fun Context.openAppSettings() {
    runCatching {
            startActivity(
                Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        .onFailure { Log.event(SettingsWrite(APP_SETTINGS_FAILED, error = ErrorClass.of(it))) }
}

/** NEARBY_WIFI_DEVICES from 13, still on 17, where discovery moved to ACCESS_LOCAL_NETWORK. */
fun localHotspotPermission(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.NEARBY_WIFI_DEVICES else null

fun Context.needsLocalHotspotPermissionFor(method: ShizukuSettings.StartMethod): Boolean {
    val permission = localHotspotPermission() ?: return false
    if (hasPermission(permission)) return false
    return method == LOOPBACK
}

/** For starts with no activity to ask from (boot, watchdog, pairing). */
fun grantLocalHotspotPermissionIfNeeded() {
    localHotspotPermission()?.let(::grantThroughServerIfNeeded)
}

private val scope = guardedScope { error ->
    Log.event(SettingsWrite(SettingsWriteWhat.PERMISSION_GRANT_FAILED, error = ErrorClass.of(error)))
}

internal fun grantThroughServerIfNeeded(permission: String) {
    val context = ShizukuApplication.appContext
    if (context.hasPermission(permission)) return

    scope.launch {
        runShellCommand("pm grant ${context.packageName} $permission")
        val what =
            if (context.hasPermission(permission)) SettingsWriteWhat.PERMISSION_GRANTED
            else SettingsWriteWhat.PERMISSION_GRANT_FAILED
        Log.event(SettingsWrite(what, permission))
    }
}
