package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun

/** From Android 14 on the notification of a start can be swiped away, and with it what the user has to do. */
class NotifRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val state = WorkerState.entries.find { it.name == intent.getStringExtra(EXTRA_STATE) } ?: return
        val method =
            ShizukuSettings.StartMethod.fromStored(intent.getIntExtra(AppConstants.EXTRA_START_METHOD, -1)) ?: return
        if (state.stillStands(AdbStartRun.inFlight)) ShizukuReceiverStarter.updateNotification(context, state, method)
    }

    companion object {
        private const val EXTRA_STATE = "state"

        internal fun intent(context: Context, state: WorkerState, method: ShizukuSettings.StartMethod): Intent =
            Intent(context, NotifRestoreReceiver::class.java)
                .putExtra(EXTRA_STATE, state.name)
                .putExtra(AppConstants.EXTRA_START_METHOD, method.stored)
    }
}
