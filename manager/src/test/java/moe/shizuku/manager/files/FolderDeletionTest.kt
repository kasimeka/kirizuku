package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderDeletionTest {
    private sealed interface Entry

    private data object Plain : Entry

    private data object Link : Entry

    private class Folder(vararg entries: Pair<String, Entry>) : Entry {
        val entries = mutableMapOf(*entries)
    }

    /** [onOpened] is what the owner of the folder does once an entry was opened. */
    private class Opened(val folder: Folder, val onOpened: (Folder, String) -> Unit = { _, _ -> }) : OpenFolder {
        override fun names() = folder.entries.keys.toList()

        override fun open(name: String): OpenFolder? {
            val inner = folder.entries[name] as? Folder ?: return null
            onOpened(folder, name)
            return Opened(inner, onOpened)
        }

        override fun remove(name: String): Boolean {
            val entry = folder.entries[name]
            val isGone = entry != null && (entry as? Folder)?.entries.isNullOrEmpty()
            if (isGone) folder.entries -= name
            return isGone
        }

        override fun close() = Unit
    }

    @Test
    fun `a folder goes with all that is in it, and nothing beside it`() {
        val home = Folder("cache" to Folder("a" to Plain, "b" to Folder("c" to Link)), "files" to Plain)
        assertTrue(Opened(home).deleteTree("cache"))
        assertEquals(setOf("files"), home.entries.keys)
    }

    @Test
    fun `what the owner puts in the place of an opened folder is not walked into`() {
        val system = Folder("keep" to Plain)
        val inner = Folder("a" to Plain)
        val home = Folder("cache" to inner)
        val swapped = Opened(home) { parent, name -> parent.entries[name] = system }
        assertFalse(swapped.deleteTree("cache"))
        assertEquals(setOf("keep"), system.entries.keys)
        assertEquals(emptySet<String>(), inner.entries.keys)
    }

    @Test fun `what is not there was not deleted`() = assertFalse(Opened(Folder()).deleteTree("cache"))
}
