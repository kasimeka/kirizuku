package moe.shizuku.manager.files

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileSearchesTest {
    @get:Rule val folder = TemporaryFolder()

    private val query
        get() = FileQuery(folder.root.path, "note", showHidden = false)

    /** Finds one file and then waits until it is let go or no longer wanted. */
    private class HeldStore(private val store: FileStore = TempFileStore()) : FileStore by store {
        val held = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        val ended = CountDownLatch(1)

        override fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End {
            val end = store.search(query, isWanted, onFound)
            held.countDown()
            while (isWanted()) {
                if (letGo.await(1, TimeUnit.MILLISECONDS)) break
            }
            ended.countDown()
            return if (isWanted()) end else TreeSearch.End.UNWANTED
        }
    }

    private fun CountDownLatch.awaitIt() = assertTrue(await(SECONDS_MAX, TimeUnit.SECONDS))

    private fun FileSearches.names(id: Int, owner: String = OWNER) =
        read(owner, id) { snapshot -> snapshot.found.map { it.entry.name.display } }

    private fun FileSearches.awaitEnd(id: Int): FileSearches.State {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS_MAX)
        while (System.nanoTime() < deadline) {
            val state = read(OWNER, id) { it.state }
            if (state != null && state != FileSearches.State.Running) return state
            Thread.onSpinWait()
        }
        error("still running")
    }

    @Test
    fun `what is found is there to read while the search runs`() {
        File(folder.root, "note.txt").writeText("")
        val store = HeldStore()
        val searches = FileSearches(store)
        val id = searches.start(OWNER, query)
        store.held.awaitIt()
        assertEquals(FileSearches.State.Running, searches.read(OWNER, id) { it.state })
        assertEquals(listOf("note.txt"), searches.names(id))
        store.letGo.countDown()
        assertEquals(FileSearches.State.Done(truncated = false), searches.awaitEnd(id))
        assertEquals(listOf("note.txt"), searches.names(id))
    }

    @Test
    fun `an owner's next search ends the one before and leaves another owner's alone`() {
        val store = HeldStore()
        val searches = FileSearches(store)
        val first = searches.start(OWNER, query)
        store.held.awaitIt()
        val theirs = searches.start("somebody else", query)
        val second = searches.start(OWNER, query)
        store.ended.awaitIt()
        assertNull(searches.names(first))
        assertEquals(emptyList<String>(), searches.names(second))
        assertEquals(emptyList<String>(), searches.names(theirs, owner = "somebody else"))
        assertNull(searches.names(theirs))
        store.letGo.countDown()
    }

    @Test
    fun `a search that is stopped ends and is forgotten`() {
        val store = HeldStore()
        val searches = FileSearches(store)
        val id = searches.start(OWNER, query)
        store.held.awaitIt()
        assertFalse(searches.stop("somebody else", id))
        assertTrue(searches.stop(OWNER, id))
        store.ended.awaitIt()
        assertNull(searches.names(id))
        assertFalse(searches.stop(OWNER, id))
    }

    @Test
    fun `a folder that cannot be read fails the search with its reason`() {
        val searches = FileSearches(TempFileStore())
        val missing = File(folder.root, "missing").path
        val id = searches.start(OWNER, FileQuery(missing, "note", showHidden = false))
        assertEquals(FileSearches.State.Failed("cannot read the folder $missing"), searches.awaitEnd(id))
    }

    @Test
    fun `a search that breaks off keeps what it had found`() {
        File(folder.root, "note.txt").writeText("")
        val breaking =
            object : FileStore by TempFileStore() {
                override fun search(
                    query: FileQuery,
                    isWanted: () -> Boolean,
                    onFound: (FoundFile) -> Unit,
                ): TreeSearch.End {
                    val _ = TempFileStore().search(query, isWanted, onFound)
                    throw IOException("the service went away")
                }
            }
        val searches = FileSearches(breaking)
        val id = searches.start(OWNER, query)
        assertEquals(FileSearches.State.Failed("the service went away"), searches.awaitEnd(id))
        assertEquals(listOf("note.txt"), searches.names(id))
    }

    private companion object {
        const val OWNER = "files"
        const val SECONDS_MAX = 10L
    }
}
