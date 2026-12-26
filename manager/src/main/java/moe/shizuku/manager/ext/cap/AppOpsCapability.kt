package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.OpMode
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** Capability provider for scoped `appops` operations (curated op metadata lives in Lua). */
class AppOpsCapability : CapabilityProvider {
    override val capability: Capability = Capability.APPOPS
    override val sliceName: String = "appops"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in
            setOf(
                "autostart_is_active",
                "autostart_gate_is_on",
                "read_denied",
                "read_op_modes",
            )

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "read_denied" -> {
                val op = m["op"].asStrOrNull() ?: AutoStartGate.OP
                val denied = AppOps.readOpDeniedInstalled(op)
                LuaValue.Array(
                    denied.map { up ->
                        LuaValue.map(
                            "user_id" to LuaValue.of(up.user.value),
                            "package_name" to LuaValue.Str(up.packageName),
                        )
                    }
                )
            }
            "set_blocked" -> {
                val op = m["op"].asStrOrNull() ?: AutoStartGate.OP
                val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val userId = m["user_id"].asIntOrNull() ?: 0
                val block = m["block"].asBoolOrNull() == true
                LuaValue.Bool(AppOps.setOpBlocked(UserPackage(UserId(userId), pkg), op, block))
            }
            "read_op_modes" -> {
                val op = m["op"].asStrOrNull() ?: return LuaValue.Array(emptyList())
                val apps =
                    m["apps"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                        val am = entry.asMapOrNull() ?: return@mapNotNull null
                        val pkg = am["package_name"].asStrOrNull() ?: return@mapNotNull null
                        val userId = am["user_id"].asIntOrNull() ?: 0
                        UserPackage(UserId(userId), pkg)
                    }
                val modes = AppOps.readOpModes(op, apps)
                LuaValue.Array(
                    modes.map { (up, mode) ->
                        LuaValue.map(
                            "user_id" to LuaValue.of(up.user.value),
                            "package_name" to LuaValue.of(up.packageName),
                            "mode" to LuaValue.of(mode.id),
                        )
                    }
                )
            }
            "set_op" -> {
                val op = m["op"].asStrOrNull() ?: return LuaValue.Bool(false)
                val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val userId = m["user_id"].asIntOrNull() ?: 0
                val modeId = m["mode"].asStrOrNull() ?: return LuaValue.Bool(false)
                val mode = OpMode.entries.firstOrNull { it.id == modeId } ?: return LuaValue.Bool(false)
                LuaValue.Bool(AppOps.setOp(UserPackage(UserId(userId), pkg), op, mode))
            }
            "autostart_gate_is_on" -> LuaValue.Bool(AutoStartGate.isOn())
            "autostart_gate_set" -> {
                val on = m["on"].asBoolOrNull() == true
                LuaValue.Bool(AutoStartGate.setOn(on))
            }
            "autostart_is_active" ->
                LuaValue.Bool(AppOps.readOpDeniedInstalled(AutoStartGate.OP).isNotEmpty())
            else -> throw IllegalArgumentException("unknown appops method: $method")
        }
    }
}
