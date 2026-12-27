package moe.shizuku.manager.files

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/** Files under [root] whose name has [text] in it, whatever its case. */
data class FileQuery(val root: String, val text: String, val showHidden: Boolean) {
    fun matches(name: String): Boolean = name.contains(text, ignoreCase = true)

    fun shows(name: String): Boolean = showHidden || !name.startsWith('.')
}

class FoundFile(val folder: String, val entry: PrivilegedFiles.RichEntry)

/** The folders that a search walks. */
interface FileTree {
    /** Null for a folder that cannot be read. */
    fun names(folder: String): List<String>?

    /** False for a link to a folder: what it leads to is searched where it is, and once. */
    fun isFolder(path: String): Boolean
}

object TreeSearch {
    const val FOUND_MAX = 10_000
    private const val FOLDERS_WAITING_MAX = 100_000

    /** Made up by the kernel: endless to walk and nothing that a person has put there. */
    private val UNSEARCHED = setOf("/proc", "/sys")

    enum class End {
        WHOLE_TREE,
        /** At [FOUND_MAX] or [FOLDERS_WAITING_MAX]. */
        LIMIT,
        UNWANTED,
    }

    /**
     * Folder by folder, the nearest first, so that what lies close to [FileQuery.root] is found at once. [isWanted] is
     * asked before each folder.
     */
    @Throws(IOException::class)
    fun run(
        query: FileQuery,
        tree: FileTree,
        isWanted: () -> Boolean,
        isOffLimits: (String) -> Boolean,
        onFound: (folder: String, name: String) -> Unit,
    ): End {
        val waiting = ArrayDeque(listOf(query.root))
        var foundCount = 0
        var leftOut = false
        while (waiting.isNotEmpty()) {
            if (!isWanted()) return End.UNWANTED
            val folder = waiting.removeFirst()
            val names = tree.names(folder)
            if (names == null && folder == query.root) throw IOException("cannot read the folder $folder")
            val paths = names.orEmpty().filter(query::shows).associateWith { FsPath.join(folder, it) }
            val allowed = paths.filterValues { !isOffLimits(it) }
            for (name in allowed.keys.filter(query::matches)) {
                if (foundCount++ == FOUND_MAX) return End.LIMIT
                onFound(folder, name)
            }
            val inside = allowed.values.filter { it !in UNSEARCHED && tree.isFolder(it) }
            val room = FOLDERS_WAITING_MAX - waiting.size
            waiting.addAll(inside.take(room))
            leftOut = leftOut || inside.size > room
        }
        return if (leftOut) End.LIMIT else End.WHOLE_TREE
    }
}

/** As the process that asks may see it. */
internal object DeviceTree : FileTree {
    override fun names(folder: String): List<String>? = File(folder).list()?.asList()

    override fun isFolder(path: String): Boolean =
        runCatching { OsConstants.S_ISDIR(Os.lstat(path).st_mode) }.getOrDefault(false)
}
