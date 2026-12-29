package moe.shizuku.manager.ext.shortcuts

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.net.toUri
import kotlin.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Until it is cancelled. Updates of the phone's own apps replace a whole namespace of `device_config`, and with it the
 * delay that makes a system action wait.
 */
internal suspend fun keepSystemActionsWaiting(context: Context, events: Set<ShortcutEvent>) {
    val actions = SystemAction.entries.filter { it.event in events }
    if (actions.isEmpty()) return
    val namespaces = actions.mapTo(mutableSetOf()) { it.namespace }
    coroutineScope {
        val looks = Channel<Unit>(Channel.CONFLATED)
        launch {
            val observer =
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val _ = looks.trySend(Unit)
                    }
                }
            try {
                namespaces.forEach { context.contentResolver.registerContentObserver(configUri(it), true, observer) }
                looks.send(Unit)
                awaitCancellation()
            } finally {
                context.contentResolver.unregisterContentObserver(observer)
            }
        }
        val putBacks = actions.mapNotNull { action -> PutBackProcess.start(action)?.let { action to it } }
        try {
            syncAfterEach(looks, SystemAction::pauseAfter) {
                Shortcuts.syncSystemActions(context).also {
                    putBacks.forEach { (action, putBack) -> putBack.remember(Shortcuts.delayBefore(context, action)) }
                }
            }
        } finally {
            putBacks.forEach { (_, putBack) -> putBack.close() }
        }
    }
}

/** What changes while [sync] runs or in the pause after it is looked at once, afterwards. */
internal suspend fun syncAfterEach(
    looks: ReceiveChannel<Unit>,
    pauseAfter: (List<SystemAction.Change>) -> Duration,
    sync: () -> List<SystemAction.Change>,
) = looks.consumeEach { delay(pauseAfter(sync())) }

/** The settings provider announces one key below it, and all that changed when a namespace is replaced. */
private fun configUri(namespace: String): Uri = "content://settings/config/$namespace".toUri()
