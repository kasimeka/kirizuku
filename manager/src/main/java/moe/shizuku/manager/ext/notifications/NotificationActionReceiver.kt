package moe.shizuku.manager.ext.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.store.ExtensionHost

/** A button that an extension gave its notification: the notification goes, and the extension hears of it. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val tag = intent.data?.schemeSpecificPart ?: return
        val action = intent.data?.fragment ?: return
        val id = ExtensionNotifications.extensionOf(tag) ?: return
        ExtensionNotifications.cancel(context, tag)
        if (ExtensionHost.find(id, context)?.manifest?.hooks?.onNotificationAction != true) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val acted = record("id" to ExtensionNotifications.idOf(tag).lua(), "action" to action.lua())
                ExtensionHost.tell(id, "on_notification_action", acted, context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val SCHEME = "notification"

        fun intent(context: Context, tag: String, action: String): Intent =
            Intent(context, NotificationActionReceiver::class.java).setData(Uri.fromParts(SCHEME, tag, action))
    }
}
