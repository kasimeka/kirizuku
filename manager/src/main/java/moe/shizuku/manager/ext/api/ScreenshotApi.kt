package moe.shizuku.manager.ext.api

import android.content.Context
import java.io.IOException
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.screenshot.Screenshots
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

internal fun screenshotApi(app: Context): ApiNamespace =
    apiNamespace("screenshot") {
        on("status") {
            val grant = ExtensionHost.permissions(app).listGrants(context.extensionId)[Capability.SCREENSHOT]
            record(
                "shizuku_running" to isShizukuRunning().lua(),
                "always_allowed" to (grant == ExtensionGrant.Permanent).lua(),
            )
        }
        on("check") {
            requireShizuku()
            LuaValue.Nil
        }
        on("take") {
            requireShizuku()
            val shot =
                try {
                    Screenshots.take(app, hasSound = args.flagOrNull("sound") == true)
                } catch (e: IOException) {
                    refuse(ApiErrorCode.FAILED, e.message ?: "the screenshot failed")
                }
            record(
                "stream" to handOver(shot.png).lua(),
                "name" to shot.name.lua(),
                "width_px" to shot.size.widthPx.lua(),
                "height_px" to shot.size.heightPx.lua(),
            )
        }
    }
