package moe.shizuku.manager.ext.store

import moe.shizuku.manager.ext.manifest.ExtensionId

/** The open pages of each extension, which can be several at once: in the app, and in an app of its own. */
internal class OpenSessions<S : AutoCloseable> {
    private val sessions = HashMap<ExtensionId, Set<S>>()

    fun add(id: ExtensionId, session: S) {
        synchronized(this) { sessions[id] = sessions[id].orEmpty() + session }
    }

    /** Whether it was the last one of [id]. */
    fun remove(id: ExtensionId, session: S): Boolean =
        synchronized(this) {
            val left = sessions[id].orEmpty() - session
            if (left.isEmpty()) sessions.remove(id) else sessions[id] = left
            left.isEmpty()
        }

    fun close(id: ExtensionId) = synchronized(this) { sessions.remove(id) }.orEmpty().forEach { it.close() }

    fun closeAll() {
        val open = synchronized(this) { sessions.values.flatten().also { sessions.clear() } }
        open.forEach { it.close() }
    }
}
