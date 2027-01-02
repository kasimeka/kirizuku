package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.store.isAllowedForGood
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.receiver.ShizukuReceiverStarter

private fun requireOfflineStart() {
    requireShizuku()
    if (!NetworkHold.isForThisUser()) {
        refuse(ApiErrorCode.UNSUPPORTED, "only the phone's main user can hold the phone offline")
    }
    if (ShizukuReceiverStarter.startAfterRestartNeedsWifi()) {
        refuse(ApiErrorCode.UNAVAILABLE, "Shizuku could not start while the phone is offline")
    }
}

internal fun networkHoldApi(app: Context): ApiNamespace =
    apiNamespace("network_hold") {
        on("status") {
            val isSupported =
                isShizukuRunning() &&
                    NetworkHold.isForThisUser() &&
                    !ShizukuReceiverStarter.startAfterRestartNeedsWifi()
            record(
                "supported" to isSupported.lua(),
                "is_set" to NetworkHold.isSetBy(context.extensionId).lua(),
                "waiting" to NetworkHold.isWaitingFor(context.extensionId).lua(),
            )
        }
        onChecked("set", { requireOfflineStart() }) {
            if (!isAllowedForGood(app, context.extensionId, Capability.NETWORK_HOLD)) {
                refuse(
                    ApiErrorCode.DENIED,
                    "a hold needs the permanent permission: allow it under the extension's permissions",
                )
            }
            changed(NetworkHold.set(app, context.extensionId), "the hold was not taken")
        }
        on("ready") {
            NetworkHold.ready(app, context.extensionId)
            LuaValue.Nil
        }
        on("unset") {
            NetworkHold.unset(app, context.extensionId)
            LuaValue.Nil
        }
    }
