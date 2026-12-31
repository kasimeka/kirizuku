package moe.shizuku.manager.adb

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.notificationManager

/**
 * Start in the pairing notification: starts Shizuku, then shows the app. Not exported, as another app must not start
 * what the user stopped; an activity, as a receiver may not open one from a notification.
 */
class StartAfterPairingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationManager.cancel(AdbPairingService.NOTIFICATION_ID)
        val _ = ShizukuReceiverStarter.start(this, forceStart = true, userInitiated = true, trigger = WADB_INTENT)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
