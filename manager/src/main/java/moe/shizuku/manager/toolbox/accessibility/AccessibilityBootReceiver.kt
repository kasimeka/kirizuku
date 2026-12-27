package moe.shizuku.manager.toolbox.accessibility

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Goes on keeping accessibility services on after a restart, for the extensions that asked for it. */
class AccessibilityBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        AccessibilityKeepAliveService.refresh(context)
    }
}
