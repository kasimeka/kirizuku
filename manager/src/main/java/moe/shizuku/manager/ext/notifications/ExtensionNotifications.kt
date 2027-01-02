package moe.shizuku.manager.ext.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.app.ExtensionOpenActivity
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionChannel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.InstalledExtension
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
    /** One of the manifest's; null for the one that every extension has. */
    val channel: ExtensionChannel?,
    val actions: List<NotificationAction>,
)

/** A button that the extension hears of. */
internal data class NotificationAction(val id: String, val label: String)

/**
 * Each extension that is on has a group of channels, so that the user can switch off one of them, or all, in Android's
 * settings. Android remembers what was chosen for one that goes and comes back.
 */
internal object ExtensionNotifications {
    private val NOTIFICATION_ID = NotificationId.EXTENSION.value
    private const val IMAGE_PX_MAX = 1_280

    /** Android silently shows no more once an app has a few dozen, and this app needs some for itself. */
    private const val SHOWN_MAX = 12

    fun areAllowed(context: Context, manifest: ExtensionManifest, channel: ExtensionChannel? = null): Boolean {
        val manager = context.notificationManager
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannelGroup(groupOf(manifest.id.value))?.isBlocked != true &&
            manager.getNotificationChannel(channelOf(manifest.id.value, channel))?.importance !=
                NotificationManager.IMPORTANCE_NONE
    }

    fun refresh(context: Context, extensions: List<InstalledExtension>) =
        extensions.filter { it.enabled }.forEach { switched(context, it.manifest, isOn = true) }

    fun switched(context: Context, manifest: ExtensionManifest, isOn: Boolean) {
        val id = manifest.id.value
        val manager = context.notificationManager
        if (!isOn || Capability.NOTIFICATIONS !in manifest.capabilities) {
            remove(context, id)
            return
        }
        manager.createNotificationChannelGroup(NotificationChannelGroup(groupOf(id), manifest.name))
        val channels = manifest.channels.ifEmpty { listOf(null) }
        channels.forEach { create(context, manifest, it) }
        val wanted = channels.map { channelOf(id, it) }
        manager.notificationChannels
            .filter { it.group == groupOf(id) && it.id !in wanted && it.id != channelOf(id, null) }
            .forEach { manager.deleteNotificationChannel(it.id) }
    }

    private fun create(context: Context, manifest: ExtensionManifest, channel: ExtensionChannel?) {
        val id = manifest.id.value
        val importance =
            when (channel?.urgency) {
                null,
                HIGH -> NotificationManager.IMPORTANCE_HIGH
                NORMAL -> NotificationManager.IMPORTANCE_DEFAULT
                LOW -> NotificationManager.IMPORTANCE_LOW
            }
        val name = channel?.name ?: context.getString(R.string.ext_channel_general)
        context.notificationManager.createNotificationChannel(
            NotificationChannel(channelOf(id, channel), name, importance).apply {
                group = groupOf(id)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    fun show(context: Context, manifest: ExtensionManifest, notification: ExtensionNotification) {
        switched(context, manifest, isOn = true)
        create(context, manifest, notification.channel)
        val channel = channelOf(manifest.id.value, notification.channel)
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
                .setContentIntent(
                    context.pendingActivity(tag.hashCode(), ExtensionOpenActivity.opening(context, manifest.id))
                )
                .apply {
                    notification.actions.forEach { action ->
                        val pressed =
                            context.pendingBroadcast(
                                "$tag:${action.id}".hashCode(),
                                NotificationActionReceiver.intent(context, tag, action.id),
                            )
                        addAction(0, action.label, pressed)
                    }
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
        makeRoom(context, manifest.id.value, tag)
        context.notificationManager.notify(tag, NOTIFICATION_ID, built)
    }

    /** The oldest of an extension's own give way to its next one. */
    private fun makeRoom(context: Context, extensionId: String, next: String) {
        val others =
            context.notificationManager.activeNotifications
                .filter { it.id == NOTIFICATION_ID && it.tag?.startsWith(tagOf(extensionId, "")) == true }
                .filter { it.tag != next }
        others.sortedByDescending { it.postTime }.drop(SHOWN_MAX - 1).forEach { cancel(context, it.tag) }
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

    /** With the channels go the notifications in them. */
    fun remove(context: Context, extensionId: String) {
        context.notificationManager.deleteNotificationChannelGroup(groupOf(extensionId))
        context.notificationManager.deleteNotificationChannel(channelOf(extensionId, null))
    }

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

    private fun groupOf(extensionId: String) = "extension:$extensionId"

    private fun channelOf(extensionId: String, channel: ExtensionChannel?) =
        listOfNotNull("extension:$extensionId", channel?.id).joinToString(":")

    private fun tagOf(extensionId: String, id: String) = "$extensionId:$id"

    fun extensionOf(tag: String): ExtensionId? = ExtensionId.parse(tag.substringBefore(':'))

    /** What the extension itself calls the notification with [tag]. */
    fun idOf(tag: String): String = tag.substringAfter(':')
}
