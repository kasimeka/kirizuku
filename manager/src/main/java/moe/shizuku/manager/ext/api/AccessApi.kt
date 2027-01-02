package moe.shizuku.manager.ext.api

import android.content.Context
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.accesslog.AccessLog
import moe.shizuku.manager.accesslog.AccessLoggers
import moe.shizuku.manager.accesslog.LogPage
import moe.shizuku.manager.accesslog.LoggedApp
import moe.shizuku.manager.accesslog.Visit
import moe.shizuku.manager.accesslog.lua
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.mayKeep
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.users.nameOf
import moe.shizuku.manager.users.otherUserOf

internal fun accessApi(app: Context): ApiNamespace =
    apiNamespace("access") {
        on("status") {
            record(
                "on" to AccessLoggers.isSetBy(app, context.extensionId).lua(),
                "running" to (AccessLog.watch != null).lua(),
            )
        }
        on("start") {
            requireShizuku()
            if (!mayKeep(app, context.extensionId, Capability.ACCESS_LOG)) {
                refuse(ApiErrorCode.DENIED, "not allowed permanently, and keeping a log needs a permission that lasts")
            }
            AccessLoggers.set(app, context.extensionId)
            // So that what follows finds the log begun, and not what happened before it.
            val _ = runBlocking { AccessLog.awaitWatch() }
            LuaValue.Nil
        }
        on("stop") {
            AccessLoggers.clear(app, context.extensionId)
            LuaValue.Nil
        }
        on("read") {
            requireShizuku()
            if (!AccessLoggers.isSetBy(app, context.extensionId)) {
                refuse(ApiErrorCode.UNAVAILABLE, "this extension does not keep the log, which start begins")
            }
            AccessLog.tellLater(app, AccessLog.read(app))
            LuaValue.Nil
        }
        on("uses") {
            val of = args.recordOrNull("app")?.app()
            AccessLog.store(app).uses(of, args.page(LIST_ROWS_MAX)).lua { it.lua(app) }
        }
        on("visits") {
            val of = args.recordOrNull("app")?.app()
            val store = AccessLog.store(app)
            store.visits(of, args.page(LIST_ROWS_MAX)).lua { visit ->
                visit.lua(app, store.usesDuring(visit).lua { it.lua(app) })
            }
        }
        on("apps") { AccessLog.store(app).apps(args.page(LIST_ROWS_MAX)).lua { it.lua(app) } }
        on("clear") {
            // Its page can be looked at before it is turned on, and the log may be another's.
            if (!ExtensionHost.isExtensionEnabled(app, owner)) {
                refuse(ApiErrorCode.UNAVAILABLE, "the extension is off")
            }
            AccessLog.store(app).clear(System.currentTimeMillis())
            LuaValue.Nil
        }
    }

private fun <T> LogPage<T>.lua(encode: (T) -> LuaValue): LuaValue =
    record("items" to rows.lua(encode), "offset" to offset.lua(), "total" to total.lua())

private fun Visit.lua(context: Context, uses: LuaValue): LuaValue =
    app.lua(
        "label" to context.nameOf(app).lua(),
        "user_name" to context.otherUserOf(app)?.lua(),
        "from" to fromMs.lua(),
        "to" to toMs.lua(),
        "received_bytes" to traffic?.receivedBytes?.lua(),
        "sent_bytes" to traffic?.sentBytes?.lua(),
        "uses" to uses,
    )

private fun LoggedApp.lua(context: Context): LuaValue =
    app.lua(
        "label" to context.nameOf(app).lua(),
        "user_name" to context.otherUserOf(app)?.lua(),
        "visits" to visits.lua(),
        "uses" to uses.lua(),
        "last_at" to lastAtMs.lua(),
    )
