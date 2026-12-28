package moe.shizuku.manager.ext.server

import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ext.manifest.ExtensionId

/** What each extension was told last. It is only written down once its hook is done, as the process can die before. */
internal class HeardEvents(private val stored: () -> SharedPreferences) {
    /** What waits for the hook of each, in order. As many as its channel holds, and the one that is told. */
    private val waiting = HashMap<ExtensionId, List<Heard>>()

    /** With what it is about to be told. */
    fun last(id: ExtensionId): Heard? =
        synchronized(this) { waiting[id]?.lastOrNull() ?: stored().getString(id.value, null)?.let(Heard::of) }

    fun waits(id: ExtensionId, event: Heard) {
        synchronized(this) { waiting[id] = waiting[id].orEmpty() + event }
    }

    fun told(id: ExtensionId, event: Heard) {
        synchronized(this) {
            if (take(id, event)) stored().edit { putString(id.value, event.stored()) }
        }
    }

    fun dropped(id: ExtensionId, event: Heard) {
        synchronized(this) {
            val _ = take(id, event)
        }
    }

    /** What still waits for [id] counts for nothing afterwards. */
    fun forget(id: ExtensionId) {
        synchronized(this) {
            waiting.remove(id)
            stored().edit { remove(id.value) }
        }
    }

    /** By identity, as the same can be told twice. */
    private fun take(id: ExtensionId, event: Heard): Boolean {
        val before = waiting[id].orEmpty()
        val left = before.filterNot { it === event }
        if (left.isEmpty()) waiting.remove(id) else waiting[id] = left
        return left.size < before.size
    }
}
