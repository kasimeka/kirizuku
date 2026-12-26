package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.runShellCommand

private enum class RebootMode(val command: String) {
    NORMAL("svc power reboot"),
    RECOVERY("svc power reboot recovery"),
    BOOTLOADER("svc power reboot bootloader"),
}

internal fun powerApi(): ApiNamespace =
    apiNamespace("power") {
        on("reboot") {
            run((args.choiceOrNull("mode", RebootMode.entries) { it.name.lowercase() } ?: RebootMode.NORMAL).command)
        }
        on("shutdown") { run("svc power shutdown") }
        on("screen_off") { run("input keyevent 223") }
    }

private fun run(command: String): LuaValue {
    requireShizuku()
    Log.event(AppEvent(AppWhat.POWER_ACTION))
    runShellCommand(command)
    return LuaValue.Nil
}
