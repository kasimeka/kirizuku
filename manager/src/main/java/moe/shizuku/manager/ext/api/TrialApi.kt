package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.AppLaunch
import moe.shizuku.manager.trial.Internet
import moe.shizuku.manager.trial.Trial
import moe.shizuku.manager.trial.TrialStart
import moe.shizuku.manager.trial.Trials
import moe.shizuku.manager.users.nameOf
import moe.shizuku.manager.users.otherUserOf

internal fun trialApi(app: Context): ApiNamespace =
    apiNamespace("trial") {
        on("status") { ownTrial()?.lua(app) ?: LuaValue.Nil }
        on("start") {
            val tested = args.app()
            val offline = args.flag("internet")
            requireShizuku()
            if (tested.packageName == app.packageName) {
                refuse(ApiErrorCode.INVALID, "kirizuku cannot be tested with itself")
            }
            when (Trials.start(app, context.extensionId, tested, offline)) {
                TrialStart.STARTED -> Unit
                TrialStart.ALREADY_ON -> refuse(ApiErrorCode.BUSY, "another app is being tested")
                TrialStart.NOT_ALLOWED ->
                    refuse(ApiErrorCode.DENIED, "not allowed permanently, and a trial needs a permission that lasts")
                TrialStart.NO_FIREWALL ->
                    refuse(ApiErrorCode.UNSUPPORTED, "this phone cannot cut one app off from the internet")
                TrialStart.REFUSED -> refuse(ApiErrorCode.FAILED, "Android did not block ${tested.packageName}")
            }
            val _ = AppLaunch.open(tested)
            LuaValue.Nil
        }
        on("stop") {
            val running = ownTrial() ?: refuse(ApiErrorCode.NOT_FOUND, "this extension tests no app")
            if (!running.isOver) {
                requireShizuku()
                Trials.look()
                if (!Trials.end(app)) refuse(ApiErrorCode.FAILED, "Android did not take everything back yet")
            }
            (ownTrial() ?: running).lua(app)
        }
    }

private fun ApiCall.ownTrial(): Trial? = Trials.current.value?.takeIf { it.owner == context.extensionId }

private fun Trial.lua(context: Context): LuaValue =
    app.lua(
        "label" to context.nameOf(app).lua(),
        "user_name" to context.otherUserOf(app)?.lua(),
        "internet" to (internet is Internet.Cut).lua(),
        "started_at" to startedAtMs.lua(),
        "over" to isOver.lua(),
        "tries" to
            tries.entries.toList().lua { (access, tries) ->
                record(
                    "access" to access.wire.lua(),
                    "count" to tries.count.lua(),
                    "last_at" to tries.lastAtMs.lua(),
                )
            },
    )
