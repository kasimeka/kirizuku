package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold

internal fun forceDarkApi(app: Context): ApiNamespace =
    apiNamespace("force_dark") {
        on("status") {
            record(
                "enabled" to ForceDark.isEnabled().lua(),
                "applied" to ForceDarkHold.isApplied().lua(),
                "has_work" to ForceDark.hasWorkToDo().lua(),
                "shizuku_running" to isShizukuRunning().lua(),
                "apps" to ForceDark.apps().sorted().lua { it.lua() },
            )
        }
        on("set_enabled") {
            val enabled = args.flag("enabled")
            ForceDark.setEnabled(enabled)
            if (!enabled) ForceDarkHold.restoreAlways()
            HidingWatchService.refresh(app)
            changed(ForceDark.isEnabled() == enabled, "force dark did not change")
        }
        on("set_forced") {
            val packageName = args.packageName("package_name").value
            val forced = args.flag("forced")
            val restart = args.flagOrNull("restart") == true
            ForceDark.setForced(packageName, forced)
            if (restart) {
                ForceDark.restart(packageName)
                HidingWatchService.refresh(app)
            }
            LuaValue.Nil
        }
        on("restart") {
            val packageName = args.packageName("package_name").value
            requireShizuku()
            ForceDark.restart(packageName)
            LuaValue.Nil
        }
    }
