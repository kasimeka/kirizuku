package moe.shizuku.manager.receiver

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import kotlin.time.Duration.Companion.milliseconds
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.service.WatchdogService.Companion.createStoppedChannel
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast

/**
 * Revives [WatchdogService] after the process was killed or frozen (Samsung "Sleeping apps"): `system_server`
 * cold-starts a process to deliver an alarm. Only checks the watchdog is alive; the server is the watchdog's job.
 */
class WatchdogAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        // Doze batches alarms and a restart can redeliver one.
        val now = System.currentTimeMillis()
        synchronized(FIRED_LOCK) {
            if (now - lastFiredAt < DEBOUNCE_MS) {
                Diag.debug(TAG, "Re-arm fired again within ${DEBOUNCE_MS.milliseconds.inWholeSeconds}s, ignored")
                return
            }
            lastFiredAt = now
        }

        val app = context.applicationContext
        if (!ShizukuSettings.getWatchdog()) {
            Diag.debug(TAG, "Watchdog is off, not re-arming")
            return
        }

        if (!WatchdogService.isRunning()) {
            if (WatchdogService.start(app)) {
                Diag.warn(TAG, "The watchdog is not running; the alarm started it again")
            } else {
                // Expected from the background without an exact alarm (not granted by default on 14+); the notice's
                // tap is a user action, from which the start is allowed.
                Diag.error(TAG, "The watchdog is not running and the platform refused to start it")
                showNotRunningNotification(app)
            }
        }
        // Each firing arms the next, even after a refusal.
        schedule(app)
    }

    /** Opening the app starts the watchdog, and from a user's tap the platform allows it. */
    private fun showNotRunningNotification(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.createStoppedChannel()
        val notification =
            NotificationCompat.Builder(context, WatchdogService.STOPPED_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.watchdog_not_running_title))
                .setContentText(context.getString(R.string.watchdog_not_running_text))
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(
                    context.pendingActivity(
                        0,
                        Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    )
                )
                .setAutoCancel(true)
                .build()
        runCatching { manager.notify(WatchdogService.NOTIFICATION_ID_NOT_RUNNING, notification) }
    }

    companion object {
        private const val TAG = "ShizukuWatchdog"

        /** WorkManager's minimum periodic interval; shorter would only cost battery. */
        private const val INTERVAL_MS = 15 * 60 * 1000L

        private const val DEBOUNCE_MS = 30_000L

        private const val REQUEST_CODE = 9001

        private val FIRED_LOCK = Any()

        @Volatile private var lastFiredAt = 0L

        internal fun pendingIntent(context: Context): PendingIntent =
            context.pendingBroadcast(REQUEST_CODE, Intent(context, WatchdogAlarmReceiver::class.java))

        /** Also at boot and app start: reboots and updates drop alarms. */
        @JvmStatic
        fun schedule(context: Context) {
            if (!ShizukuSettings.getWatchdog()) return
            val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val at = SystemClock.elapsedRealtime() + INTERVAL_MS
            val pending = pendingIntent(context)
            try {
                // Non-wakeup: wireless debugging cannot recover with the screen off anyway.
                manager.set(AlarmManager.ELAPSED_REALTIME, at, pending)
                Diag.debug(TAG, "Watchdog backstop armed for ${INTERVAL_MS.milliseconds.inWholeMinutes} minutes' time")
            } catch (e: SecurityException) {
                Diag.warn(TAG, "Could not arm the watchdog backstop", e)
            } catch (e: IllegalStateException) {
                Diag.warn(TAG, "Could not arm the watchdog backstop", e)
            }
        }

        @JvmStatic
        fun cancel(context: Context) {
            val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            manager.cancel(pendingIntent(context))
        }
    }
}
