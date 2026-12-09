package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.log.CancelReason
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.start.clearStartingStatus
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.worker.AdbStartWorker

class NotifCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The same stop the stop button makes: the watchdog must not bring back a start
        // somebody just called off, and the progress it showed has to end with it.
        ShizukuSettings.setManuallyStopped(true)
        // A cancel is best effort: there may be no WorkManager to cancel anything in, and a stop
        // the user asked for must still happen when there is none.
        if (context.ensureWorkManager()) {
            val _ = runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(AdbStartWorker.UNIQUE_WORK_NAME)
            }
        }
        LockedBootStartService.cancelRun(CancelReason.CANCELLED_FROM_NOTIFICATION) {}
        clearStartingStatus()
        val nm = context.notificationManager
        nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
    }
}
