package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.runShellCommand

private enum class RebootMode(val command: String, val needsRoot: Boolean = false) {
    NORMAL("svc power reboot"),
    RECOVERY("svc power reboot recovery"),
    BOOTLOADER("svc power reboot bootloader"),

    /** init takes this from root alone. */
    SOFT("setprop ctl.restart zygote", needsRoot = true),
}

internal fun powerApi(): ApiNamespace =
    apiNamespace("power") {
        on("reboot") {
            val mode = args.choiceOrNull("mode", RebootMode.entries) { it.name.lowercase() } ?: RebootMode.NORMAL
            run(mode.command, mode.needsRoot)
        }
        on("shutdown") { run("svc power shutdown") }
        on("screen_off") { run("input keyevent 223") }
        // Android starts it again by itself.
        on("restart_system_ui") {
            requireForPower(needsRoot = true)
            if (!ShizukuShell.ok("kill $(pidof com.android.systemui)")) {
                refuse(ApiErrorCode.FAILED, "the system UI was not stopped")
            }
            LuaValue.Nil
        }
    }

private fun run(command: String, needsRoot: Boolean = false): LuaValue {
    requireForPower(needsRoot)
    runShellCommand(command)
    return LuaValue.Nil
}

private fun requireForPower(needsRoot: Boolean) {
    requireShizuku()
    if (needsRoot && liveServerKind() != ROOT) refuse(ApiErrorCode.UNAVAILABLE, "Shizuku does not run as root")
    Log.event(AppEvent(AppWhat.POWER_ACTION))
}
