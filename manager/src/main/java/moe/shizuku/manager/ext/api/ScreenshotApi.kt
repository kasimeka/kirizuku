package moe.shizuku.manager.ext.api

import android.content.Context
import java.io.IOException
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.screenshot.Screenshot
import moe.shizuku.manager.ext.screenshot.ScreenshotCues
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
            val taken =
                try {
                    Screenshots.take(
                        app,
                        ScreenshotCues(
                            sound = args.flagOrNull("sound") == true,
                            flash = args.flagOrNull("flash") == true,
                        ),
                    )
                } catch (e: IOException) {
                    refuse(ApiErrorCode.FAILED, e.message ?: "the screenshot failed")
                }
            context.pickedUris.add(listOf(taken.uri.toString()))
            taken.lua()
        }
    }

private fun Screenshot.lua(): LuaValue =
    record(
        "uri" to uri.toString().lua(),
        "path" to path.lua(),
        "name" to name.lua(),
        "width_px" to size.widthPx.lua(),
        "height_px" to size.heightPx.lua(),
        "size_bytes" to sizeBytes.lua(),
    )
