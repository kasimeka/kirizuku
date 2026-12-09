package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.CancelReason
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RequestDecision
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.start.startMethodOf
import moe.shizuku.manager.worker.AdbStartWorker

class NotifAttemptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Retry the method the start was asked for, not whatever is default now.
        val startMethod =
            intent.getIntExtra(
                AppConstants.EXTRA_START_METHOD,
                ShizukuSettings.getStartMethod(),
            )

        // User-initiated ("Retry now") never wait for Wi-Fi. It replaces the start in flight, and
        // one the foreground service began before the unlock is not queued work for the enqueue
        // to replace: it is cancelled first, and the new one queued once it has really ended.
        LockedBootStartService.cancelRun(CancelReason.ATTEMPT_NOW_FROM_NOTIFICATION) {
            val record =
                StartRequest(
                    trigger = StartTrigger.NOTIFICATION_RETRY,
                    method = startMethodOf(startMethod),
                    forced = false,
                    userInitiated = true,
                    replacesInFlight = true,
                    decision = RequestDecision.STARTED,
                )
            Log.work(record) { id ->
                record.handling =
                    AdbStartWorker.enqueue(context, startMethod, immediate = true, record, id) ?: RequestHandling.QUEUED
            }
        }
    }
}
