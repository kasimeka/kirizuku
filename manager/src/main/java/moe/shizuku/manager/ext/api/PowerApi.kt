package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.PowerControl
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
        on("charging") { charging() }
        onChecked("set_charge_limit", { requireRoot() }) {
            val percent = args.intOrNull("percent", PowerControl.LIMIT_PERCENT)
            if (PowerControl.charging() == PowerControl.Charging.Unsupported) {
                refuse(ApiErrorCode.UNSUPPORTED, "this phone has no charge limit that is safe to set")
            }
            if (!PowerControl.setChargeLimit(percent)) refuse(ApiErrorCode.FAILED, "the phone did not keep the limit")
            charging()
        }
        on("cpu") { cpu() }
        onChecked("set_cpu", { requireRoot() }) {
            val policy = args.int("policy", 0..Int.MAX_VALUE)
            val maxKhz = args.intOrNull("max_khz", 1..Int.MAX_VALUE)
            val governor = args.textOrNull("governor")
            val cluster =
                PowerControl.clusters().find { it.policy == policy }
                    ?: refuse(ApiErrorCode.NOT_FOUND, "no such policy: $policy")
            if (maxKhz != null && maxKhz !in cluster.frequenciesKhz) {
                refuse(ApiErrorCode.INVALID, "'max_khz' is not one of 'frequencies_khz'")
            }
            if (governor != null && governor !in cluster.governors) {
                refuse(ApiErrorCode.INVALID, "'governor' is not one of 'governors'")
            }
            if (!PowerControl.setCluster(cluster, maxKhz, governor)) {
                refuse(ApiErrorCode.FAILED, "the phone did not keep it")
            }
            cpu()
        }
        onChecked("reset_cpu", { requireRoot() }) {
            if (!PowerControl.resetCpu()) refuse(ApiErrorCode.FAILED, "the phone did not take it back")
            cpu()
        }
    }

private fun charging(): LuaValue =
    when (val now = if (isServerRoot()) PowerControl.charging() else PowerControl.Charging.Unsupported) {
        PowerControl.Charging.Unsupported -> record("supported" to false.lua())
        is PowerControl.Charging.Limit -> record("supported" to true.lua(), "limit_percent" to now.percent?.lua())
    }

private fun cpu(): LuaValue {
    val clusters = if (isServerRoot()) PowerControl.clusters() else emptyList()
    return record(
        "supported" to clusters.isNotEmpty().lua(),
        "clusters" to
            clusters.lua {
                record(
                    "policy" to it.policy.lua(),
                    "first_core" to it.cores.first.lua(),
                    "last_core" to it.cores.last.lua(),
                    "governor" to it.governor.lua(),
                    "governors" to it.governors.lua { name -> name.lua() },
                    "max_khz" to it.maxKhz.lua(),
                    "frequencies_khz" to it.frequenciesKhz.lua { khz -> khz.lua() },
                )
            },
    )
}

private fun run(command: String, needsRoot: Boolean = false): LuaValue {
    requireForPower(needsRoot)
    runShellCommand(command)
    return LuaValue.Nil
}

private fun requireForPower(needsRoot: Boolean) {
    requireShizuku()
    if (needsRoot) requireRoot()
    Log.event(AppEvent(AppWhat.POWER_ACTION))
}
