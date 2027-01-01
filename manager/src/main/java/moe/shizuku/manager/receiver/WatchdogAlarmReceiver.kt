package moe.shizuku.manager.receiver

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WatchdogServiceEvent
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.service.WatchdogService.Companion.createStoppedChannel
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast

/**
 * Revives [WatchdogService] after the process was killed or frozen (Samsung "Sleeping apps"): `system_server`
 * cold-starts a process to deliver an alarm. Only checks the watchdog is alive; the server is the watchdog's job.
 */
class WatchdogAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        // Doze batches alarms and a restart can redeliver one.
        val now = SystemClock.elapsedRealtime()
        // Of two at once the second sees the first's time, and counts as the repeat.
        val before = lastFiredAt.getAndUpdate { if (isRepeated(it, now)) it else now }
        if (isRepeated(before, now)) {
            Log.event(WatchdogServiceEvent(ALARM_REPEATED))
            return
        }

        val app = context.applicationContext
        if (!ShizukuSettings.getWatchdog() || !BackgroundPart.WATCHDOG.mayRunNow()) {
            Log.event(WatchdogServiceEvent(ALARM_WATCHDOG_OFF))
            return
        }

        if (!WatchdogService.isRunning()) {
            if (WatchdogService.start(app)) {
                Log.event(WatchdogServiceEvent(ALARM_REVIVED))
            } else {
                // Expected from the background without an exact alarm (not granted by default on 14+); the notice's
                // tap is a user action, from which the start is allowed.
                Log.event(WatchdogServiceEvent(ALARM_REVIVE_REFUSED))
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
        val _ = runCatching { manager.notify(WatchdogService.NOTIFICATION_ID_NOT_RUNNING, notification) }
    }

    companion object {
        /** WorkManager's minimum periodic interval; shorter would only cost battery. */
        private const val INTERVAL_MS = 15 * 60 * 1000L

        private const val DEBOUNCE_MS = 30_000L

        private const val REQUEST_CODE = 9001

        private val lastFiredAt = AtomicReference<Long?>(null)

        internal fun isRepeated(before: Long?, now: Long): Boolean = before != null && now - before < DEBOUNCE_MS

        internal fun pendingIntent(context: Context): PendingIntent =
            context.pendingBroadcast(REQUEST_CODE, Intent(context, WatchdogAlarmReceiver::class.java))

        /** Also at boot and app start: reboots and updates drop alarms. */
        @JvmStatic
        fun schedule(context: Context) {
            if (!ShizukuSettings.getWatchdog() || !BackgroundPart.WATCHDOG.mayRunNow()) return
            val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val at = SystemClock.elapsedRealtime() + INTERVAL_MS
            val pending = pendingIntent(context)
            try {
                // Non-wakeup: wireless debugging cannot recover with the screen off anyway.
                // Exact where that is granted: from Android 12 only an exact alarm may start the service it revives.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
                    manager.set(AlarmManager.ELAPSED_REALTIME, at, pending)
                } else {
                    manager.setExact(AlarmManager.ELAPSED_REALTIME, at, pending)
                }
                Log.event(WatchdogServiceEvent(BACKSTOP_ARMED))
            } catch (e: SecurityException) {
                Log.event(WatchdogServiceEvent(BACKSTOP_ARM_FAILED, ErrorClass.of(e)))
            } catch (e: IllegalStateException) {
                Log.event(WatchdogServiceEvent(BACKSTOP_ARM_FAILED, ErrorClass.of(e)))
            }
        }

        @JvmStatic
        fun cancel(context: Context) {
            val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            manager.cancel(pendingIntent(context))
        }
    }
}
