package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.startMethodOf
import moe.shizuku.manager.stop.Background
import moe.shizuku.manager.worker.AdbStartWorker

class NotifAttemptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Retry the method the start was asked for, not whatever is default now.
        val startMethod =
            ShizukuSettings.StartMethod.fromStored(intent.getIntExtra(AppConstants.EXTRA_START_METHOD, -1))
                ?: ShizukuSettings.getStartMethod()

        // WorkManager is out of reach then, so the start under way is kept, or one that needs no queue is made.
        if (!context.isUserUnlockedCompat()) {
            ShizukuReceiverStarter.start(
                context,
                userInitiated = true,
                startMethod = startMethod,
                trigger = NOTIFICATION_RETRY,
            )
            return
        }

        Background.startWanted(context.applicationContext)
        ShizukuSettings.noteStartWantedSinceBoot()
        // User-initiated ("Retry now") never wait for Wi-Fi. It replaces the start in flight, and
        // one the foreground service began before the unlock is not queued work for the enqueue
        // to replace: it is cancelled first, and the new one queued once it has really ended.
        LockedBootStartService.cancelRun(ATTEMPT_NOW_FROM_NOTIFICATION) {
            val record =
                StartRequest(
                    trigger = NOTIFICATION_RETRY,
                    method = startMethodOf(startMethod),
                    forced = false,
                    userInitiated = true,
                    replacesInFlight = true,
                    decision = STARTED,
                )
            WatchdogGuard.startWanted()
            StartStatusReporter.starting()
            Log.work(record) { id ->
                val refused = AdbStartWorker.enqueue(context, startMethod, immediate = true, record, id)
                record.handling = refused ?: QUEUED
                if (refused != null) StartStatusReporter.failed(context.getString(R.string.start_failed))
            }
        }
    }
}
