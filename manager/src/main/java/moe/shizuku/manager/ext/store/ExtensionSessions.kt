package moe.shizuku.manager.ext.store

import androidx.lifecycle.ViewModel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiPickerRequest

/**
 * The sessions of the extensions among the open pages. A page covered by another, or taken down by a rotation, finds
 * its extension as it left it; a session ends when its page is closed.
 */
class ExtensionSessions : ViewModel() {
    private class Page(val session: ExtensionSession) {
        val picker = OpenedPicker()
    }

    private val pages = HashMap<ExtensionId, Page>()

    fun of(extension: InstalledExtension): ExtensionSession {
        val id = extension.manifest.id
        return pages[id]?.session?.takeUnless { it.isClosed }
            // Another version of it may have closed the one before.
            ?: ExtensionHost.createSession(ExtensionHost.find(id) ?: extension).also {
                pages[id] = Page(it)
                it.start()
            }
    }

    fun opensPicker(id: ExtensionId, request: UiPickerRequest): Boolean = pages[id]?.picker?.opens(request) == true

    fun keepOnly(open: List<InstalledExtension>) {
        val ids = open.map { it.manifest.id }
        pages.keys.filterNot { it in ids }.forEach(::close)
    }

    override fun onCleared() = keepOnly(emptyList())

    private fun close(id: ExtensionId) {
        val session = pages.remove(id)?.session ?: return
        ExtensionHost.onSessionClosed(id, session)
        session.close()
    }
}
