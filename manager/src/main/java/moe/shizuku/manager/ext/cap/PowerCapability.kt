package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand

/** Scoped power actions capability (`svc power` and sleep keyevent). */
class PowerCapability : CapabilityProvider {
    override val capability: Capability = Capability.POWER_ACTIONS
    override val sliceName: String = "power.actions"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        if (!ShizukuStateMachine.isRunning()) {
            return LuaValue.Bool(false)
        }
        val map = args.asMapOrNull().orEmpty()
        val command =
            when (method) {
                "reboot" ->
                    when (map["mode"].asStrOrNull() ?: "normal") {
                        "normal" -> "svc power reboot"
                        "recovery" -> "svc power reboot recovery"
                        "bootloader" -> "svc power reboot bootloader"
                        else -> throw IllegalArgumentException("unsupported reboot mode")
                    }
                "shutdown" -> "svc power shutdown"
                "screen_off" -> "input keyevent 223"
                else -> throw IllegalArgumentException("unknown power.actions method: $method")
            }
        Log.event(AppEvent(AppWhat.POWER_ACTION))
        runShellCommand(command)
        return LuaValue.Bool(true)
    }
}
