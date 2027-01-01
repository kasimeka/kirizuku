package moe.shizuku.manager.ext.api

import android.content.Context
import android.os.Build
import java.io.IOException
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.screenshot.ProtectedWindows
import moe.shizuku.manager.ext.screenshot.Screenshots
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

internal fun screenshotApi(app: Context): ApiNamespace =
    apiNamespace("screenshot") {
        on("status") {
            val grants = ExtensionHost.permissions(app).listGrants(context.extensionId)
            record(
                "shizuku_running" to isShizukuRunning().lua(),
                "always_allowed" to (grants[Capability.SCREENSHOT] == ExtensionGrant.Permanent).lua(),
                "protected_supported" to canShowProtected().lua(),
                "protected_always_allowed" to (grants[Capability.SCREENSHOT_SECURE] == ExtensionGrant.Permanent).lua(),
            )
        }
        onNeeding("check", NEEDS) {
            requireShizuku()
            if (showsProtected()) requireProtected()
            LuaValue.Nil
        }
        onNeeding("take", NEEDS) {
            requireShizuku()
            val windows =
                if (showsProtected()) {
                    requireProtected()
                    ProtectedWindows.SHOWN
                } else {
                    ProtectedWindows.BLACK
                }
            val shot =
                try {
                    Screenshots.take(app, hasSound = args.flagOrNull("sound") == true, windows)
                } catch (e: IOException) {
                    refuse(ApiErrorCode.FAILED, e.message ?: "the screenshot failed")
                }
            record(
                "stream" to handOver(shot.png).lua(),
                "name" to shot.name.lua(),
                "width_px" to shot.size.widthPx.lua(),
                "height_px" to shot.size.heightPx.lua(),
                "contains_protected" to (shot.hasProtected?.lua() ?: LuaValue.Nil),
            )
        }
    }

/** Nobody is asked for protected windows while none can be shown. */
private val NEEDS: ApiNeeds = {
    if (showsProtected()) requireProtected()
    setOfNotNull(Capability.SCREENSHOT, Capability.SCREENSHOT_SECURE.takeIf { showsProtected() })
}

private fun requireProtected() {
    requireRoot()
    if (!canShowProtected()) refuse(ApiErrorCode.UNSUPPORTED, "this needs Android 12 or later")
}

private fun ApiCall.showsProtected(): Boolean = args.flagOrNull("protected") == true

private fun canShowProtected(): Boolean = isServerRoot() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
