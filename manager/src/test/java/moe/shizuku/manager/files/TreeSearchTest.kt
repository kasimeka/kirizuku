package moe.shizuku.manager.files

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TreeSearchTest {
    /** Folders end in a slash; everything else is a file. */
    private class Tree(vararg paths: String) : FileTree {
        private val folders = paths.filter { it.endsWith("/") }.map { it.dropLast(1).ifEmpty { "/" } }.toSet()
        private val children = paths.map { it.removeSuffix("/") }.filter { it.isNotEmpty() }.groupBy(FsPath::parentOf)
        val read = ArrayList<String>()

        override fun names(folder: String): List<String>? {
            read += folder
            return if (folder in folders) children[folder].orEmpty().map { it.substringAfterLast('/') } else null
        }

        override fun isFolder(path: String) = path in folders || path.endsWith("closed")
    }

    private fun check(
        tree: Tree,
        text: String,
        expected: List<String>,
        root: String = "/a",
        showHidden: Boolean = false,
        end: TreeSearch.End = TreeSearch.End.WHOLE_TREE,
        isWanted: () -> Boolean = { true },
        isOffLimits: (String) -> Boolean = { false },
    ) {
        val found = ArrayList<String>()
        val ended =
            TreeSearch.run(FileQuery(root, text, showHidden), tree, isWanted, isOffLimits) { folder, name ->
                found += FsPath.join(folder, name)
            }
        assertEquals(expected, found)
        assertEquals(end, ended)
    }

    @Test
    fun `what is near comes first, whatever the case of its name`() {
        val tree = Tree("/a/", "/a/b/", "/a/b/c/", "/a/b/c/Note.txt", "/a/b/NOTES/", "/a/my note.md", "/a/other.txt")
        check(tree, "note", listOf("/a/my note.md", "/a/b/NOTES", "/a/b/c/Note.txt"))
    }

    @Test
    fun `a hidden folder is walked only on request`() {
        val tree = Tree("/a/", "/a/.git/", "/a/.git/note", "/a/.note")
        check(tree, "note", emptyList())
        check(tree, "note", listOf("/a/.note", "/a/.git/note"), showHidden = true)
    }

    @Test
    fun `a folder that cannot be read is passed over, unless it is the one asked for`() {
        val tree = Tree("/a/", "/a/closed", "/a/note")
        check(tree, "note", listOf("/a/note"))
        assertEquals(listOf("/a", "/a/closed"), tree.read)
        assertThrows(IOException::class.java) { check(tree, "note", emptyList(), root = "/a/closed") }
    }

    @Test
    fun `the kernel's own folders are not walked from outside`() {
        val tree = Tree("/", "/proc/", "/proc/note", "/sys/", "/sys/note", "/note")
        check(tree, "note", listOf("/note"), root = "/")
        check(tree, "note", listOf("/proc/note"), root = "/proc")
    }

    @Test
    fun `what is off limits is neither found nor walked`() {
        val tree = Tree("/a/", "/a/note.own/", "/a/note.own/note", "/a/note")
        check(tree, "note", listOf("/a/note"), isOffLimits = { it == "/a/note.own" })
        assertEquals(listOf("/a"), tree.read)
    }

    @Test
    fun `it stops before the next folder once nobody wants it`() {
        val tree = Tree("/a/", "/a/note", "/a/b/", "/a/b/note")
        var folderCount = 0
        check(tree, "note", listOf("/a/note"), end = TreeSearch.End.UNWANTED, isWanted = { folderCount++ == 0 })
    }

    @Test
    fun `it ends at the most that it gives`() {
        val names = List(TreeSearch.FOUND_MAX + 1) { "/a/note$it" }
        check(Tree("/a/", *names.toTypedArray()), "note", names.dropLast(1), end = TreeSearch.End.LIMIT)
    }
}
