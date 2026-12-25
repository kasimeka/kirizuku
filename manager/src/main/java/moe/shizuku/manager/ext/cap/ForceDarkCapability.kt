package moe.shizuku.manager.ext.cap

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `forcedark` (per-app HWUI force dark hold). */
class ForceDarkCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.FORCEDARK
    override val sliceName: String = "forcedark"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("status", "is_active")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "status" -> {
                ShizukuStateMachine.update()
                LuaValue.map(
                    "enabled" to LuaValue.Bool(ForceDark.isEnabled()),
                    "applied" to LuaValue.Bool(ForceDarkHold.isApplied()),
                    "running" to LuaValue.Bool(ShizukuStateMachine.isRunning()),
                    "apps" to LuaValue.Array(ForceDark.apps().sorted().map(LuaValue::Str)),
                )
            }
            "set_enabled" -> {
                val enabled = m["enabled"].asBoolOrNull() == true
                ForceDark.setEnabled(enabled)
                if (!enabled) ForceDarkHold.restoreAlways()
                HidingWatchService.refresh(context.applicationContext)
                LuaValue.Bool(ForceDark.isEnabled())
            }
            "set_forced" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                val forced = m["forced"].asBoolOrNull() == true
                val restart = m["restart"].asBoolOrNull() == true
                ForceDark.setForced(pkg, forced)
                if (restart) {
                    ForceDark.restart(pkg)
                    HidingWatchService.refresh(context.applicationContext)
                }
                LuaValue.Bool(true)
            }
            "restart_app" -> {
                val pkg = m["package_name"].asStrOrNull().orEmpty()
                ForceDark.restart(pkg)
                LuaValue.Bool(true)
            }
            "is_active" -> LuaValue.Bool(ForceDark.hasWorkToDo())
            else -> throw IllegalArgumentException("unknown forcedark method: $method")
        }
    }
}
