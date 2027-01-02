package moe.shizuku.manager.ext.api

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import moe.shizuku.manager.ext.manifest.ExtensionChannel
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.notifications.ExtensionNotification
import moe.shizuku.manager.ext.notifications.ExtensionNotifications
import moe.shizuku.manager.ext.notifications.NotificationAction
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

/** Enough for a package name, which has up to 255, and what an extension adds to it. */
private const val ID_LENGTH_MAX = 320
private const val TITLE_LENGTH_MAX = 256
private const val BODY_LENGTH_MAX = 1_024
private const val ACTION_LENGTH_MAX = 32

/** Android shows no more. */
private const val ACTIONS_MAX = 3

internal fun notificationsApi(app: Context): ApiNamespace =
    apiNamespace("notifications") {
        on("status") {
            val manifest = manifest()
            val channel = args.textOrNull("channel")?.let { manifest.channel(it) }
            record("allowed" to ExtensionNotifications.areAllowed(app, manifest, channel).lua())
        }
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
                    channel = args.textOrNull("channel")?.let { manifest.channel(it) },
                    actions =
                        args.records("actions", ACTIONS_MAX).map {
                            NotificationAction(it.text("id", ID_LENGTH_MAX), it.text("label", ACTION_LENGTH_MAX))
                        },
                )
            // Turned off while it was at work, and its channels are gone.
            if (!ExtensionHost.isExtensionEnabled(app, owner)) {
                refuse(ApiErrorCode.UNAVAILABLE, "the extension is off")
            }
            if (!ExtensionNotifications.areAllowed(app, manifest, notification.channel)) {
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

private fun ExtensionManifest.channel(id: String): ExtensionChannel =
    channels.firstOrNull { it.id == id } ?: refuse(ApiErrorCode.INVALID, "the manifest has no channel '$id'")

private fun ApiCall.pickedUriOrNull(name: String): Uri? = args.textOrNull(name)?.let { pickedUri(name).toUri() }

private fun ApiCall.manifest(): ExtensionManifest =
    ExtensionHost.find(context.extensionId)?.manifest ?: refuse(ApiErrorCode.NOT_FOUND, "the extension is gone")
