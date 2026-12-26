package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.toolbox.ringerlock.RingerLock

internal fun ringerApi(app: Context): ApiNamespace =
    apiNamespace("ringer") {
        on("status") {
            record(
                "supported" to RingerLock.isSupported().lua(),
                "enabled" to RingerLock.isEnabled().lua(),
                "locked" to RingerLock.locked(app).lua(),
                "has_work" to RingerLock.hasWorkToDo().lua(),
                "current_mode" to RingerLock.modeName(RingerLock.currentMode(app))?.lowercase()?.lua(),
                "held_mode" to RingerLock.modeName(ShizukuSettings.getRingerLockMode())?.lowercase()?.lua(),
                "shizuku_running" to isShizukuRunning().lua(),
            )
        }
        on("set_enabled") {
            val enabled = args.flag("enabled")
            if (enabled && !RingerLock.isSupported()) {
                refuse(ApiErrorCode.UNSUPPORTED, "the ringer can be locked from Android 15 on")
            }
            RingerLock.setEnabled(app, enabled)
            changed(RingerLock.isEnabled() == enabled, "the ringer lock did not change")
        }
    }
