package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors
import moe.shizuku.manager.authorization.TemporaryGrants

/**
 * Fires when a temporary grant expires. Runs the binder revocation on a single-threaded executor so broadcasts
 * cannot spawn unbounded threads.
 */
class TemporaryGrantReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val pending = goAsync()
        executor.execute {
            try {
                TemporaryGrants.sweepExpired(app)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "temporary-grant-expiry").apply { isDaemon = true }
        }
    }
}
