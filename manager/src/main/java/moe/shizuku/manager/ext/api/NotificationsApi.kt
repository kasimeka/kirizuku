package moe.shizuku.manager.ext.api

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.notifications.ExtensionNotification
import moe.shizuku.manager.ext.notifications.ExtensionNotifications
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

private const val ID_LENGTH_MAX = 64
private const val TITLE_LENGTH_MAX = 256
private const val BODY_LENGTH_MAX = 1_024

internal fun notificationsApi(app: Context): ApiNamespace =
    apiNamespace("notifications") {
        on("status") { record("allowed" to ExtensionNotifications.areAllowed(app, manifest()).lua()) }
        on("show") {
            val manifest = manifest()
            val notification =
                ExtensionNotification(
                    id = args.text("id", ID_LENGTH_MAX),
                    title = args.text("title", TITLE_LENGTH_MAX),
                    text = args.textOrNull("text", BODY_LENGTH_MAX),
                    image = pickedUriOrNull("image_uri"),
                    opens = pickedUriOrNull("open_uri"),
                    shares = pickedUriOrNull("share_uri"),
                    edits = pickedUriOrNull("edit_uri"),
                    deletes = pickedUriOrNull("delete_uri"),
                )
            if (!ExtensionNotifications.areAllowed(app, manifest)) {
                refuse(ApiErrorCode.DENIED, "Android's settings do not let this extension show notifications")
            }
            ExtensionNotifications.show(app, manifest, notification)
            LuaValue.Nil
        }
        on("cancel") {
            ExtensionNotifications.cancel(app, owner, args.text("id", ID_LENGTH_MAX))
            LuaValue.Nil
        }
    }

private fun ApiCall.pickedUriOrNull(name: String): Uri? = args.textOrNull(name)?.let { pickedUri(name).toUri() }

private fun ApiCall.manifest(): ExtensionManifest =
    ExtensionHost.find(context.extensionId)?.manifest ?: refuse(ApiErrorCode.NOT_FOUND, "the extension is gone")
