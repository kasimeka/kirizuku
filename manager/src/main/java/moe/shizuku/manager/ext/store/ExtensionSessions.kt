package moe.shizuku.manager.ext.store

import androidx.lifecycle.ViewModel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.ExtensionSession

/**
 * The sessions of the extensions among the open pages. A page covered by another, or taken down by a rotation, finds
 * its extension as it left it; a session ends when its page is closed.
 */
class ExtensionSessions : ViewModel() {
    private val sessions = HashMap<ExtensionId, ExtensionSession>()

    fun of(extension: InstalledExtension): ExtensionSession {
        val id = extension.manifest.id
        return sessions[id]?.takeUnless { it.isClosed }
            ?: ExtensionHost.createSession(extension).also {
                sessions[id] = it
                it.start()
            }
    }

    fun keepOnly(open: List<InstalledExtension>) {
        val ids = open.map { it.manifest.id }
        sessions.keys.filterNot { it in ids }.forEach(::close)
    }

    override fun onCleared() = keepOnly(emptyList())

    private fun close(id: ExtensionId) {
        val session = sessions.remove(id) ?: return
        ExtensionHost.onSessionClosed(id, session)
        session.close()
    }
}
