package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread
import moe.shizuku.manager.start.callOffStarts
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.stopShizuku
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.notificationManager

class NotifCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // A server that runs is not this notification's to stop, but one that is being replaced is.
        if (ShizukuStateMachine.get() == RUNNING) {
            callOffStarts(context, CANCELLED_FROM_NOTIFICATION)
        } else {
            val pending = goAsync()
            val _ =
                thread(name = "start-cancelled") {
                    try {
                        // The watchdog must not bring back a start somebody just called off.
                        val _ = stopShizuku(context, StopMark.STOP, byUser = true)
                    } finally {
                        pending.finish()
                    }
                }
        }
        val nm = context.notificationManager
        nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
    }
}
