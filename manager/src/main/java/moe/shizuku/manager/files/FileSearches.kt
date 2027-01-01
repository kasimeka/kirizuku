package moe.shizuku.manager.files

import java.io.IOException
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.utils.WithoutRoot

/** Searches that run in the background, one for each owner: the next one of an owner ends the one before. */
class FileSearches(private val files: FileStore) {
    sealed interface State {
        data object Running : State

        /** [truncated] when there is more than a search gives. */
        data class Done(val truncated: Boolean) : State

        data class Failed(val message: String) : State
    }

    /** What is found so far, in the order it was found. */
    class Snapshot(val state: State, val found: List<FoundFile>)

    private class Search(val id: Int) {
        private val found = ArrayList<FoundFile>()
        private var state: State = State.Running

        @Volatile var isWanted = true
        val changes = Changes()

        fun add(file: FoundFile) {
            synchronized(this) { found += file }
            changes.mark()
        }

        fun end(how: State) {
            synchronized(this) { state = how }
            changes.mark()
        }

        @Synchronized fun <T> read(read: (Snapshot) -> T): T = read(Snapshot(state, found))
    }

    private val searches = LinkedHashMap<String, Search>()
    private var idLast = 0

    @Synchronized
    fun start(owner: String, query: FileQuery): Int {
        searches.remove(owner)?.isWanted = false
        if (searches.size == OWNERS_MAX) {
            val oldest = searches.keys.first()
            searches.remove(oldest)?.isWanted = false
        }
        idLast += 1
        val search = Search(idLast)
        searches[owner] = search
        thread(
            name = "kiri-file-search-$idLast",
            isDaemon = true,
            block = WithoutRoot.carried { run(search, query) },
        )
        return idLast
    }

    /** Null for a search that is not this owner's latest. [read] keeps nothing of what it is given. */
    fun <T> read(owner: String, id: Int, read: (Snapshot) -> T): T? = find(owner, id)?.read(read)

    /** Null for a search that is not this owner's latest. */
    fun followed(owner: String, id: Int): Followed? =
        find(owner, id)?.let { search ->
            Followed.Changing(search.changes) { search.read { it.state } != State.Running }
        }

    @Synchronized
    fun stop(owner: String, id: Int): Boolean {
        val search = find(owner, id) ?: return false
        search.isWanted = false
        searches.remove(owner)
        return true
    }

    @Synchronized private fun find(owner: String, id: Int): Search? = searches[owner]?.takeIf { it.id == id }

    private fun run(search: Search, query: FileQuery) {
        search.end(
            try {
                val end = files.search(query, isWanted = { search.isWanted }, onFound = search::add)
                State.Done(truncated = end == TreeSearch.End.LIMIT)
            } catch (e: IOException) {
                State.Failed(e.message ?: "the search broke off")
            }
        )
    }

    companion object {
        private const val OWNERS_MAX = 4

        /** The searches of the phone's own files. */
        val onDevice by lazy { FileSearches(FilesBackend) }
    }
}
