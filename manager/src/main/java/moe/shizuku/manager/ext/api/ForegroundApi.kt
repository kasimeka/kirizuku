package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.foreground.Asked
import moe.shizuku.manager.ext.foreground.ForegroundListeners
import moe.shizuku.manager.ext.foreground.GRACE_MS_MAX
import moe.shizuku.manager.ext.foreground.Listening
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

private const val APPS_MAX = 256
private const val MS_PER_S = 1_000L

internal fun foregroundApi(app: Context): ApiNamespace =
    apiNamespace("foreground") {
        fun ApiCall.listen(asked: Asked): LuaValue {
            requireShizuku()
            if (ExtensionHost.find(context.extensionId)?.manifest?.hooks?.onAppChanged != true) {
                refuse(ApiErrorCode.UNSUPPORTED, "the manifest has no 'hooks.on_app_changed'")
            }
            if (!ExtensionHost.permissions(app).check(context.extensionId, asked.capability)) {
                refuse(ApiErrorCode.DENIED, "allowed only once, and listening needs a permission that lasts")
            }
            ForegroundListeners.set(app, context.extensionId, asked)
            return LuaValue.Nil
        }
        on("status") {
            val listening = ForegroundListeners.of(app, context.extensionId)
            val named = listening as? Listening.Named
            record(
                "listening" to (listening != null).lua(),
                "apps" to LuaValue.Array(named?.packages.orEmpty().map { it.lua() }),
                "grace_s" to named?.graceMs?.let { (it / MS_PER_S).lua() },
                "shizuku_running" to isShizukuRunning().lua(),
            )
        }
        on("set") { listen(Asked.Listed(args.graceMs())) }
        on("set_any") { listen(args.chosenApps()) }
        on("clear") {
            ForegroundListeners.clear(app, context.extensionId)
            LuaValue.Nil
        }
    }

private fun ApiArgs.graceMs(): Long? = intOrNull("grace_s", 1..(GRACE_MS_MAX / MS_PER_S).toInt())?.let { it * MS_PER_S }

internal fun ApiArgs.chosenApps(): Asked {
    val apps = packageNamesOrNull("apps", APPS_MAX)?.map { it.value }?.toSet()
    val graceMs = graceMs()
    if (apps == null && graceMs != null) refuse(ApiErrorCode.INVALID, "'grace_s' needs 'apps'")
    return if (apps == null) Asked.EveryApp else Asked.Chosen(apps, graceMs)
}
