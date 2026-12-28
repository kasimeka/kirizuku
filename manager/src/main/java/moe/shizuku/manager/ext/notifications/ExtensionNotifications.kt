package moe.shizuku.manager.ext.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.app.ExtensionOpenActivity
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.stored.ExtensionFiles
import moe.shizuku.manager.toolbox.files.shareChooser
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast

internal data class ExtensionNotification(
    val id: String,
    val title: String,
    val text: String?,
    val image: Uri?,
    /** What a tap opens. */
    val opens: Uri?,
    /** What a button hands to another app. */
    val shares: Uri?,
    /** What a button opens to be changed. */
    val edits: Uri?,
    /** What a button deletes, without asking. */
    val deletes: Uri?,
)

/** Each extension has a channel of its own, so that the user can switch one off in Android's settings. */
internal object ExtensionNotifications {
    private val NOTIFICATION_ID = NotificationId.EXTENSION.value
    private const val IMAGE_PX_MAX = 1_280

    fun areAllowed(context: Context, manifest: ExtensionManifest): Boolean =
        context.notificationManager.areNotificationsEnabled() &&
            context.notificationManager.getNotificationChannel(channelOf(manifest.id.value))?.importance !=
                NotificationManager.IMPORTANCE_NONE

    fun show(context: Context, manifest: ExtensionManifest, notification: ExtensionNotification) {
        val channel = channelOf(manifest.id.value)
        context.notificationManager.createNotificationChannel(
            NotificationChannel(channel, manifest.name, NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        val picture =
            notification.image?.let { image ->
                runCatching { context.contentResolver.loadThumbnail(image, Size(IMAGE_PX_MAX, IMAGE_PX_MAX), null) }
                    .getOrNull()
            }
        val tag = tagOf(manifest.id.value, notification.id)
        val built =
            NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setSubText(manifest.name)
                .setContentTitle(notification.title)
                .setContentText(notification.text)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(onLockScreen(context, channel, manifest, notification))
                .setAutoCancel(true)
                .apply {
                    notification.opens?.let {
                        // A private one is for the extension to show, not for a gallery that may remember it.
                        val isPrivate = ExtensionFiles.owns(context, manifest.id, it.toString())
                        val viewer =
                            if (isPrivate) ExtensionOpenActivity.showing(context, manifest.id, it)
                            else view(context, it)
                        setContentIntent(context.pendingActivity(tag.hashCode(), viewer))
                    }
                    notification.edits?.let {
                        val editor = context.pendingActivity(tag.hashCode(), edit(context, it))
                        addAction(0, context.getString(R.string.ext_notification_edit), editor)
                    }
                    notification.shares?.let {
                        val chooser = context.pendingActivity(tag.hashCode(), shareChooser(context, listOf(it)))
                        addAction(0, context.getString(R.string.ext_notification_share), chooser)
                    }
                    notification.deletes?.let {
                        val deletion =
                            context.pendingBroadcast(
                                tag.hashCode(),
                                NotificationDeleteReceiver.intent(context, tag, it),
                            )
                        addAction(0, context.getString(R.string.ext_notification_delete), deletion)
                    }
                    picture?.let { showing(it) }
                }
                .build()
        context.notificationManager.notify(tag, NOTIFICATION_ID, built)
    }

    /** Without the picture, which may show what the lock keeps private. */
    private fun onLockScreen(
        context: Context,
        channel: String,
        manifest: ExtensionManifest,
        notification: ExtensionNotification,
    ): Notification =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setSubText(manifest.name)
            .setContentTitle(notification.title)
            .setContentText(notification.text)
            .build()

    fun cancel(context: Context, extensionId: String, id: String) = cancel(context, tagOf(extensionId, id))

    fun cancel(context: Context, tag: String) = context.notificationManager.cancel(tag, NOTIFICATION_ID)

    /** With the channel go the notifications in it. */
    fun remove(context: Context, extensionId: String) =
        context.notificationManager.deleteNotificationChannel(channelOf(extensionId))

    private fun NotificationCompat.Builder.showing(picture: Bitmap) {
        setLargeIcon(picture)
        setStyle(NotificationCompat.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?))
    }

    private fun view(context: Context, uri: Uri): Intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, context.contentResolver.getType(uri))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun edit(context: Context, uri: Uri): Intent =
        Intent(Intent.ACTION_EDIT)
            .setDataAndType(uri, context.contentResolver.getType(uri))
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )

    private fun channelOf(extensionId: String) = "extension:$extensionId"

    private fun tagOf(extensionId: String, id: String) = "$extensionId:$id"

    fun extensionOf(tag: String): ExtensionId? = ExtensionId.parse(tag.substringBefore(':'))
}
