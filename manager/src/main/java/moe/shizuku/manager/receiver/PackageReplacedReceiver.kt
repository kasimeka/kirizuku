package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import rikka.shizuku.Shizuku

/**
 * Fallback after an app upgrade: if the old server failed its online self-replacement and exited fail-closed, restart
 * the server using the user's configured start method.
 */
class PackageReplacedReceiver : BroadcastReceiver() {

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                val shouldRestart =
                    isDownAtALook(UPGRADE_LOOKS_MS, isUp = Shizuku::pingBinder, wait = ::delay) &&
                        ShizukuSettings.getServerRanSinceBoot() &&
                        BackgroundPart.START.mayRunNow()
                if (shouldRestart) {
                    ShizukuReceiverStarter.start(app, trigger = StartTrigger.PACKAGE_REPLACED)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
