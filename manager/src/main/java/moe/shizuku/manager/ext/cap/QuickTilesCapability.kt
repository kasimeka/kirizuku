package moe.shizuku.manager.ext.cap

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Manages whether Kirizuku's own declared Quick Settings tiles are offered to the system tile picker. */
class QuickTilesCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.QUICKTILES
    override val sliceName: String = "quicktiles"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "list_app_tiles" -> listAppTiles()
            "set_tile_enabled" -> {
                val raw = requireNotNull(map["component"].asStrOrNull()) { "component is required" }
                val component = ComponentName.unflattenFromString(raw)
                    ?: throw IllegalArgumentException("invalid component: $raw")
                require(component.packageName == context.packageName) { "can only toggle own tiles" }
                val enabled = map["enabled"].asBoolOrNull() ?: true
                context.packageManager.setComponentEnabledSetting(
                    component,
                    if (enabled) {
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    } else {
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    },
                    PackageManager.DONT_KILL_APP,
                )
                LuaValue.Bool(true)
            }
            else -> throw IllegalArgumentException("unknown quicktiles method: $method")
        }
    }

    private fun listAppTiles(): LuaValue {
        val pm = context.packageManager
        val intent = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        val rows =
            pm.queryIntentServices(intent, PackageManager.MATCH_DISABLED_COMPONENTS)
                .mapNotNull { it.serviceInfo }
                .filter { it.permission == Manifest.permission.BIND_QUICK_SETTINGS_TILE }
                .map { info ->
                    val component = ComponentName(info.packageName, info.name)
                    val iconDrawable =
                        if (info.icon != 0) {
                            runCatching { context.resources.getResourceEntryName(info.icon) }.getOrNull()
                        } else {
                            null
                        }
                    val enabled =
                        when (pm.getComponentEnabledSetting(component)) {
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
                            else -> true
                        }
                    Triple(info.loadLabel(pm).toString(), component.flattenToString(), iconDrawable to enabled)
                }
                .sortedBy { (label, _, _) -> label.lowercase() }
                .map { (label, component, pair) ->
                    val (iconDrawable, enabled) = pair
                    LuaValue.map(
                        "component" to LuaValue.of(component),
                        "label" to LuaValue.of(label),
                        "icon_drawable" to (if (iconDrawable != null) LuaValue.of(iconDrawable) else LuaValue.Nil),
                        "enabled" to LuaValue.Bool(enabled),
                    )
                }
        return LuaValue.Array(rows)
    }
}
