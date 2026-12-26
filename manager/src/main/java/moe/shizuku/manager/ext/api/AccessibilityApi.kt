package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.accessibility.AccessibilitySettings

internal fun accessibilityApi(app: Context): ApiNamespace =
    apiNamespace("accessibility") {
        on("status") {
            record(
                "keep_alive" to AccessibilityKeepAlive.isEnabled(app).lua(),
                "auto_boot" to AccessibilityKeepAlive.isAutoBoot(app).lua(),
                "pinned_count" to AccessibilityKeepAlive.pinned(app).size.lua(),
                "shizuku_running" to isShizukuRunning().lua(),
            )
        }
        on("services") {
            val enabled = AccessibilitySettings.enabled(app)
            val pinned = AccessibilityKeepAlive.pinned(app)
            AccessibilitySettings.installed(app).pageOf(args.page(LIST_ROWS_MAX)) { service ->
                record(
                    "id" to service.id.lua(),
                    "label" to service.label.lua(),
                    "app_label" to service.appLabel.lua(),
                    "package_name" to service.packageName.lua(),
                    "enabled" to (service.id in enabled).lua(),
                    "pinned" to (service.id in pinned).lua(),
                )
            }
        }
        on("set_enabled") {
            val id = args.text("id")
            val enabled = args.flag("enabled")
            if (AccessibilitySettings.installed(app).none { it.id == id }) {
                refuse(ApiErrorCode.NOT_FOUND, "no accessibility service is named $id")
            }
            val done = AccessibilitySettings.setEnabled(app, id, enabled)
            if (done && AccessibilityKeepAlive.isEnabled(app)) {
                if (enabled) AccessibilityKeepAlive.pin(app, id) else AccessibilityKeepAlive.unpin(app, id)
                AccessibilityKeepAliveService.refresh(app)
            }
            changed(done, "Android kept the service as it was")
        }
        on("set_keep_alive") {
            val enabled = args.flag("enabled")
            AccessibilityKeepAlive.setEnabled(app, enabled)
            if (enabled) {
                AccessibilityKeepAlive.pinAll(app, AccessibilitySettings.enabled(app))
            } else {
                AccessibilityKeepAlive.clearPinned(app)
            }
            AccessibilityKeepAliveService.refresh(app)
            changed(AccessibilityKeepAlive.isEnabled(app) == enabled, "keep alive did not change")
        }
        on("set_auto_boot") {
            val enabled = args.flag("enabled")
            AccessibilityKeepAlive.setAutoBoot(app, enabled)
            changed(AccessibilityKeepAlive.isAutoBoot(app) == enabled, "start on boot did not change")
        }
    }
