package moe.shizuku.manager.start

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.runShellCommand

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
fun Context.needsLocalNetworkPermissionFor(@ShizukuSettings.StartMethod method: Int): Boolean {
    val permission = localNetworkPermission() ?: return false
    if (hasPermission(permission)) return false
    return method == ShizukuSettings.StartMethod.WIRELESS || EnvironmentUtils.getAdbTcpPort() <= 0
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
        .onFailure { Diag.warn(AppConstants.TAG, "Could not open app settings", it) }
}

/** NEARBY_WIFI_DEVICES from 13, still on 17, where discovery moved to ACCESS_LOCAL_NETWORK. */
fun localHotspotPermission(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.NEARBY_WIFI_DEVICES else null

fun Context.needsLocalHotspotPermissionFor(@ShizukuSettings.StartMethod method: Int): Boolean {
    val permission = localHotspotPermission() ?: return false
    if (hasPermission(permission)) return false
    return method == ShizukuSettings.StartMethod.LOOPBACK
}

/** For starts with no activity to ask from (boot, watchdog, pairing). */
fun grantLocalHotspotPermissionIfNeeded() {
    localHotspotPermission()?.let(::grantThroughServerIfNeeded)
}

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal fun grantThroughServerIfNeeded(permission: String) {
    val context = ShizukuApplication.appContext
    if (context.hasPermission(permission)) return

    scope.launch {
        val output = runShellCommand("pm grant ${context.packageName} $permission")
        if (context.hasPermission(permission)) {
            Diag.info(AppConstants.TAG, "Granted $permission through the running server")
        } else {
            Diag.warn(
                AppConstants.TAG,
                "Could not grant $permission through the server" + (output?.let { ": $it" } ?: ""),
            )
        }
    }
}
