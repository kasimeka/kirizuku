package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.RotationMode
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.service.HidingWatchService

internal fun rotationApi(app: Context): ApiNamespace =
    apiNamespace("rotation") {
        on("status") {
            record(
                "supported" to RotationOverride.isSupported().lua(),
                "enabled" to RotationOverride.isEnabled().lua(),
                "has_work" to (RotationOverride.isSupported() && RotationOverride.hasWorkToDo()).lua(),
                "shizuku_running" to isShizukuRunning().lua(),
                "modes" to LuaValue.MapVal(RotationOverride.modes().mapValues { it.value.name.lowercase().lua() }),
            )
        }
        on("set_enabled") {
            val enabled = args.flag("enabled")
            requireRotation()
            val done = RotationOverride.setEnabled(enabled)
            if (done) HidingWatchService.refresh(app)
            changed(done, "rotation did not change")
        }
        on("set_mode") {
            val packageName = args.packageName("package_name").value
            val mode = args.choice("mode", RotationMode.entries) { it.name.lowercase() }
            requireRotation()
            requireShizuku()
            val done = RotationOverride.setMode(packageName, mode)
            if (done) HidingWatchService.refresh(app)
            changed(done, "the rotation of $packageName did not change")
        }
    }

private fun requireRotation() {
    if (!RotationOverride.isSupported()) refuse(ApiErrorCode.UNSUPPORTED, "this Android cannot turn single apps")
}
