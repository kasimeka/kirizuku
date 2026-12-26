package moe.shizuku.manager.ext.api

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.service.quicksettings.TileService
import moe.shizuku.manager.ext.vm.LuaValue

/** Which of this app's own Quick Settings tiles the system offers. */
internal fun quickTilesApi(app: Context): ApiNamespace =
    apiNamespace("quick_tiles") {
        on("list") {
            val manager = app.packageManager
            tiles(app)
                .sortedBy { it.loadLabel(manager).toString().lowercase() }
                .lua { tile ->
                    val component = ComponentName(tile.packageName, tile.name)
                    val icon = tile.icon.takeIf { it != 0 }
                    record(
                        "component" to component.flattenToString().lua(),
                        "label" to tile.loadLabel(manager).toString().lua(),
                        "icon_drawable" to
                            icon?.let { runCatching { app.resources.getResourceEntryName(it) }.getOrNull() }?.lua(),
                        "enabled" to isOffered(manager, component).lua(),
                    )
                }
        }
        on("set_enabled") {
            val name = args.text("component")
            val tile =
                tiles(app).map { ComponentName(it.packageName, it.name) }.firstOrNull { it.flattenToString() == name }
                    ?: refuse(ApiErrorCode.NOT_FOUND, "this app has no tile $name")
            app.packageManager.setComponentEnabledSetting(
                tile,
                if (args.flag("enabled")) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                },
                PackageManager.DONT_KILL_APP,
            )
            LuaValue.Nil
        }
    }

private fun tiles(app: Context): List<ServiceInfo> =
    app.packageManager
        .queryIntentServices(
            Intent(TileService.ACTION_QS_TILE).setPackage(app.packageName),
            PackageManager.MATCH_DISABLED_COMPONENTS,
        )
        .mapNotNull { it.serviceInfo }
        .filter { it.permission == Manifest.permission.BIND_QUICK_SETTINGS_TILE }

private fun isOffered(manager: PackageManager, tile: ComponentName): Boolean =
    manager.getComponentEnabledSetting(tile) !in
        setOf(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
        )
