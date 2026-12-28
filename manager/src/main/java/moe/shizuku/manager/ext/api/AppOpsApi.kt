package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.OpMode
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.users.UserPackage

private const val APPS_MAX = 4_096
private const val APPS_CHANGED_MAX = 64
private val OP_NAME = Regex("[A-Za-z0-9_:.]{1,128}")

internal fun appOpsApi(): ApiNamespace =
    apiNamespace("appops") {
        on("modes") {
            val op = args.op()
            val apps = args.records("apps", APPS_MAX).map { it.app() }
            requireShizuku()
            AppOps.readOpModes(op, apps).lua(apps)
        }
        on("denied") {
            val op = args.op()
            requireShizuku()
            AppOps.readOpDeniedInstalled(op).sortedWith(compareBy({ it.packageName }, { it.user.value })).pageOf(
                args.page(LIST_ROWS_MAX)
            ) {
                it.lua()
            }
        }
        on("set_mode") {
            val app = args.app()
            val op = args.op()
            val mode = args.choice("mode", OpMode.entries) { it.id }
            requireShizuku()
            changed(AppOps.setOp(app, op, mode), "Android kept $op of ${app.packageName} as it was")
        }
        on("set_modes") {
            val op = args.op()
            val mode = args.choice("mode", OpMode.entries) { it.id }
            val apps = args.records("apps", APPS_CHANGED_MAX).map { it.app() }
            requireShizuku()
            AppOps.setOpModes(op, apps, mode).lua(apps)
        }
        on("set_blocked") {
            val app = args.app()
            val op = args.op()
            val blocked = args.flag("blocked")
            requireShizuku()
            val done =
                if (op == AutoStartGate.OP) AutoStartGate.choose(app, blocked)
                else AppOps.setOpBlocked(app, op, blocked)
            changed(done, "Android kept $op of ${app.packageName} as it was")
        }
    }

/** The switch that lifts every block of apps starting by themselves and puts them back. */
internal fun autostartApi(): ApiNamespace =
    apiNamespace("autostart") {
        on("status") {
            val blocked = if (isShizukuRunning()) AppOps.readOpDeniedInstalled(AutoStartGate.OP) else null
            record(
                "op" to AutoStartGate.OP.lua(),
                "gate_on" to AutoStartGate.isOn().lua(),
                "blocked_count" to blocked?.size?.lua(),
            )
        }
        on("set_gate") {
            val enabled = args.flag("enabled")
            requireShizuku()
            changed(AutoStartGate.setOn(enabled), "not every app could be changed")
        }
    }

private fun Map<UserPackage, OpMode>.lua(apps: List<UserPackage>): LuaValue = apps.lua { app ->
    app.lua("mode" to (this[app] ?: OpMode.DEFAULT).id.lua())
}

private fun ApiArgs.op(): String =
    text("op").also { if (!OP_NAME.matches(it)) refuse(ApiErrorCode.INVALID, "'op' must be the name of an app op") }
