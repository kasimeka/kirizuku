package moe.shizuku.manager.ext.api

import android.content.Context
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ext.app.AppChange
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.app.OpenedInbox
import moe.shizuku.manager.ext.app.parts
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

internal fun appApi(app: Context): ApiNamespace =
    apiNamespace("app") {
        on("status") { record("state" to ExtensionApps.state(app, manifest()).name.lowercase().lua()) }
        on("add") { runBlocking { manifest().let { ExtensionApps.choose(app, it, it.app?.parts.orEmpty()) } }.lua() }
        on("remove") { runBlocking { ExtensionApps.remove(app, context.extensionId) }.lua() }
        on("opened") {
            OpenedInbox.take(context.extensionId)?.let { opened ->
                context.pickedUris.add(opened.files.map { it.uri })
                record(
                    "action" to opened.action.wire.lua(),
                    "files" to
                        opened.files.lua { file ->
                            record(
                                "uri" to file.uri.lua(),
                                "name" to file.name.lua(),
                                "mime_type" to file.mimeType?.lua(),
                            )
                        },
                    "refused" to opened.refused.lua { it.lua() },
                )
            } ?: LuaValue.Nil
        }
    }

private fun ApiCall.manifest(): ExtensionManifest =
    ExtensionHost.find(context.extensionId)?.manifest?.takeIf { it.app != null }
        ?: refuse(ApiErrorCode.UNSUPPORTED, "the manifest has no 'app'")

private fun AppChange.lua(): LuaValue =
    when (this) {
        AppChange.Done -> LuaValue.Nil
        is AppChange.Failed -> refuse(ApiErrorCode.FAILED, reason)
    }
