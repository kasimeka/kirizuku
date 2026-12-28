package moe.shizuku.manager.ext.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.ExtensionNews

/** The Delete button of an extension's notification: the file goes, and the notification with it. */
class NotificationDeleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val file = intent.data ?: return
        val tag = intent.getStringExtra(EXTRA_TAG) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // One that is gone already counts as deleted; a refusal throws.
                val done = runCatching { context.contentResolver.delete(file, null, null) }.isSuccess
                if (done) {
                    ExtensionNotifications.cancel(context, tag)
                    ExtensionNotifications.extensionOf(tag)?.let(ExtensionNews::tell)
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.ext_notification_delete_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val EXTRA_TAG = "tag"

        fun intent(context: Context, tag: String, file: Uri): Intent =
            Intent(context, NotificationDeleteReceiver::class.java).setData(file).putExtra(EXTRA_TAG, tag)
    }
}
