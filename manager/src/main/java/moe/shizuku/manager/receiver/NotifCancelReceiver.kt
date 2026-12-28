package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.start.askToStop
import moe.shizuku.manager.start.callOffStarts
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.notificationManager

class NotifCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The same stop the stop button makes: the watchdog must not bring back a start somebody just called off.
        callOffStarts(context, CANCELLED_FROM_NOTIFICATION)
        // A server that runs is not this notification's to stop, but one that is being replaced is.
        if (ShizukuStateMachine.get() == STARTING) askToStop(byUser = true)
        val nm = context.notificationManager
        nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
    }
}
