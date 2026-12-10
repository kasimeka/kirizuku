package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.authorization.TemporaryGrants

/**
 * Fires when a temporary grant expires. Uses a single-threaded executor with a bounded queue: any already-queued
 * sweep covers all expired UIDs, so rejected excess broadcasts finish immediately without leaking [PendingResult].
 */
class TemporaryGrantReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val pending = goAsync()
        try {
            executor.execute {
                try {
                    TemporaryGrants.sweepExpired(app)
                } finally {
                    pending.finish()
                }
            }
        } catch (_: RejectedExecutionException) {
            pending.finish()
        }
    }

    private companion object {
        const val MAX_PENDING_SWEEPS = 4

        val executor =
            ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(MAX_PENDING_SWEEPS),
                ThreadFactory { runnable -> Thread(runnable, "temporary-grant-expiry").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy(),
            )
    }
}
