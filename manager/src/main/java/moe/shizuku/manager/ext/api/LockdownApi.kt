package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.lockdown.LockdownScope
import moe.shizuku.manager.lockdown.LockdownStart
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.lockdown.PhoneLook
import moe.shizuku.manager.lockdown.canBeLeftWith
import moe.shizuku.manager.manage.AppLaunch
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.labelOf

private fun requireOwner(app: Context) {
    requireShizuku()
    if (UserId.self().value != 0) {
        refuse(ApiErrorCode.UNSUPPORTED, "only the phone's main user can lock it down")
    }
    if (!GrantAuthenticator.isAvailable(app)) {
        refuse(ApiErrorCode.UNAVAILABLE, "the phone has no screen lock, so nobody could end a lockdown")
    }
}

internal fun lockdownApi(app: Context): ApiNamespace =
    apiNamespace("lockdown") {
        on("status") {
            val lockdown = Lockdowns.current.value
            record(
                "available" to GrantAuthenticator.isAvailable(app).lua(),
                "on" to (lockdown != null).lua(),
                "only" to (lockdown?.scope as? LockdownScope.Only)?.app?.lua(),
                "never_locked" to PhoneLook.needed(app).sorted().lua { it.lua() },
            )
        }
        onChecked("check", { requireOwner(app) }) { LuaValue.Nil }
        onChecked("start", { requireOwner(app) }) {
            val scope = scope(app)
            val stillOpen =
                when (val begun = Lockdowns.start(app, context.extensionId, scope)) {
                    is LockdownStart.Started -> begun.stillOpen
                    LockdownStart.AlreadyOn -> refuse(ApiErrorCode.BUSY, "the phone is locked down already")
                    LockdownStart.NothingLocked -> refuse(ApiErrorCode.FAILED, "Android locked none of the apps")
                }
            // Whoever gets the phone is not to begin in the screen that it was locked from.
            when (scope) {
                is LockdownScope.AllBut -> Lockdowns.goHome()
                is LockdownScope.Only -> AppLaunch.open(scope.app)
            }
            record("still_open" to stillOpen.toList().lua { it.lua("label" to app.labelOf(it).lua()) })
        }
    }

/** One of `apps`, `only` and `only_front`. */
private fun ApiCall.scope(app: Context): LockdownScope {
    val only = args.recordOrNull("only")?.app()
    return when {
        only != null -> LockdownScope.Only(only.orRefuse(app))
        args.flagOrNull("only_front") == true -> {
            val front = HidingForeground.readDump() ?: refuse(ApiErrorCode.NOT_FOUND, "no app is in front")
            LockdownScope.Only(front.orRefuse(app))
        }
        else -> LockdownScope.AllBut(args.apps())
    }
}

private fun UserPackage.orRefuse(app: Context): UserPackage {
    if (!PhoneLook.apps(app).canBeLeftWith(this, PhoneLook.unsuspendable(app))) {
        refuse(ApiErrorCode.NOT_FOUND, "the phone cannot be left with $packageName")
    }
    return this
}
