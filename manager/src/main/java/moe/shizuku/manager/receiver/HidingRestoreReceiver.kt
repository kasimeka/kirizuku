package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HoldRequests
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow

/**
 * What the hiding notifications can be asked for: put the settings back, or start hiding for the listed apps again;
 * from the countdown, end every hold or give each a minute more; and the alarm at a hold's deadline.
 *
 * Restore suspends the rule rather than emptying the lists, because the lists say which apps object and that has not
 * changed; the user is asking for their settings now, while the app is still open. It does the two writes and leaves
 * the watch to notice, which keeps the one thing that owns the state - the reconciliation pass - as the only thing that
 * hides or restores. The countdown's actions are requests the next pass takes, for the same reason.
 */
class HidingRestoreReceiver : BroadcastReceiver() {

    @Suppress("TooGenericExceptionCaught") // Shell writes can fail any way; the receiver must still finish.
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        // A receiver is given seconds, and these are shell writes, which are blocking calls on
        // the main thread, which is where a broadcast lands. Until it finishes, the broadcast also
        // keeps the phone awake, which is what lets a deadline's pass run with the screen off.
        val pending = goAsync()

        thread(name = "hiding-notification") {
            try {
                // Each leaves the rule in a state worth watching again, and the watch may have
                // stood itself down while Shizuku was away, so each ends by asking it for a pass.
                when (intent.action) {
                    Hiding.ACTION_RESTORE_HIDING -> {
                        HidingLists.setPaused(true)
                        Hiding.restoreAll(RESTORED_BY_HAND)
                        HidingWatchService.refresh(app)
                    }

                    Hiding.ACTION_RESUME_HIDING -> {
                        HidingLists.setPaused(false)
                        // Nothing would put back what is hidden after a stop.
                        if (BackgroundPart.HIDING_WATCH.mayRunNow()) Hiding.reconcile()
                        HidingWatchService.refresh(app)
                    }

                    Hiding.ACTION_RESTORE_HOLDS -> {
                        HoldRequests.ask(RESTORE_NOW)
                        HidingWatchService.passNow(app)
                    }

                    Hiding.ACTION_ADD_MINUTE -> {
                        HoldRequests.ask(ADD_MINUTE)
                        HidingWatchService.passNow(app)
                    }

                    Hiding.ACTION_HOLD_DEADLINE -> HidingWatchService.passNow(app)

                    else -> return@thread
                }
            } catch (e: Exception) {
                Log.event(HidingEvent(RESTORE_ACTION_FAILED, error = ErrorClass.of(e)))
            } finally {
                pending.finish()
            }
        }
    }
}
