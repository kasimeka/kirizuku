package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.authorization.Confirmation
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.ext.auth.Asked
import moe.shizuku.manager.ext.auth.Confirmations
import moe.shizuku.manager.ext.vm.LuaValue

private const val REASON_LENGTH_MAX = 200

internal fun authApi(app: Context): ApiNamespace =
    apiNamespace("auth") {
        on("status") { record("available" to GrantAuthenticator.isAvailable(app).lua()) }
        on("confirm") {
            val reason = args.text("reason", REASON_LENGTH_MAX)
            blocking { Confirmations.ask(context.extensionId, reason) }.lua()
        }
    }

/** Nothing but a confirmation is a yes: what guards an action with it goes ahead on `ok` alone. */
internal fun Asked.lua(): LuaValue =
    when (this) {
        is Asked.Answered ->
            when (confirmation) {
                Confirmation.CONFIRMED -> LuaValue.Nil
                Confirmation.REFUSED -> refuse(ApiErrorCode.DENIED, "the user did not confirm")
                Confirmation.UNAVAILABLE -> refuse(ApiErrorCode.UNAVAILABLE, "the phone has no screen lock")
            }
        Asked.NotShown -> refuse(ApiErrorCode.DENIED, "the extension's screen has to be open to ask the user")
        Asked.Busy -> refuse(ApiErrorCode.BUSY, "the user is being asked already")
    }
