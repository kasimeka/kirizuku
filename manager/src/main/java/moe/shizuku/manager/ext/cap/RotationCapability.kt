package moe.shizuku.manager.ext.cap

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.manage.RotationMode
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `rotation` (per-app orientation override). */
class RotationCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.ROTATION
    override val sliceName: String = "rotation"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("status", "is_supported", "is_active")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "status" -> {
                ShizukuStateMachine.update()
                val modes =
                    RotationOverride.modes().mapValues { (_, mode) ->
                        LuaValue.Str(mode.name.lowercase())
                    }
                LuaValue.map(
                    "supported" to LuaValue.Bool(RotationOverride.isSupported()),
                    "enabled" to LuaValue.Bool(RotationOverride.isEnabled()),
                    "running" to LuaValue.Bool(ShizukuStateMachine.isRunning()),
                    "modes" to LuaValue.MapVal(modes),
                )
            }
            "set_enabled" -> {
                val enabled = m["enabled"].asBoolOrNull() == true
                val ok = RotationOverride.setEnabled(enabled)
                if (ok) HidingWatchService.refresh(context.applicationContext)
                LuaValue.Bool(ok)
            }
            "set_mode" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val modeName = m["mode"].asStrOrNull().orEmpty().uppercase()
                val mode = RotationMode.from(modeName)
                val ok = RotationOverride.setMode(pkg, mode)
                if (ok) HidingWatchService.refresh(context.applicationContext)
                LuaValue.Bool(ok)
            }
            "is_supported" -> LuaValue.Bool(RotationOverride.isSupported())
            "is_active" -> LuaValue.Bool(RotationOverride.isSupported() && RotationOverride.hasWorkToDo())
            else -> throw IllegalArgumentException("unknown rotation method: $method")
        }
    }
}
