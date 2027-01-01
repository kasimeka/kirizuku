package moe.shizuku.manager.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build

/** A channel's settings are frozen once it exists, so this only has an effect the first time [id] is created. */
fun NotificationManager?.createChannelCompat(
    id: String,
    name: String,
    importance: Int,
    showBadge: Boolean = true,
) {
    if (this == null) return
    val channel = NotificationChannel(id, name, importance)
    channel.setShowBadge(showBadge)
    createNotificationChannel(channel)
}

val Context.notificationManager: NotificationManager
    get() = getSystemService(NotificationManager::class.java)

private const val UPDATE_IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

fun Context.pendingActivity(requestCode: Int, intent: Intent): PendingIntent =
    PendingIntent.getActivity(this, requestCode, intent, UPDATE_IMMUTABLE)

fun Context.pendingService(requestCode: Int, intent: Intent): PendingIntent =
    PendingIntent.getService(this, requestCode, intent, UPDATE_IMMUTABLE)

fun Context.pendingBroadcast(requestCode: Int, intent: Intent): PendingIntent =
    PendingIntent.getBroadcast(this, requestCode, intent, UPDATE_IMMUTABLE)

/** The special-use type constant exists from Android 14; before it the manifest's types apply. */
fun Service.startForegroundSpecialUse(id: Int, notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
        startForeground(id, notification)
    }
}

/**
 * False when the platform refused foreground promotion, calling [onRefused] and stopping the service instead of
 * crashing.
 */
fun Service.tryStartForegroundSpecialUse(
    id: Int,
    notification: Notification,
    onRefused: (Exception) -> Unit,
): Boolean =
    try {
        startForegroundSpecialUse(id, notification)
        true
    } catch (e: IllegalStateException) {
        onRefused(e)
        giveUp()
        false
    } catch (e: SecurityException) {
        onRefused(e)
        giveUp()
        false
    }
