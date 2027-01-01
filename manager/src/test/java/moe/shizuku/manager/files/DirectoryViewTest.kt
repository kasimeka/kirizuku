package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectoryViewTest {
    private fun entry(
        name: String,
        kind: ModeBits.EntryKind = ModeBits.EntryKind.REGULAR_FILE,
        size: Long = 0L,
        modified: Long = 0L,
        targetKind: ModeBits.EntryKind? = null,
    ) =
        PrivilegedFiles.RichEntry(
            name = FsPath.fromDisplay(name),
            kind = kind,
            mode = 0,
            uid = 0,
            gid = 0,
            size = size,
            modified = modified,
            symlinkTarget = null,
            selinuxContext = null,
            targetKind = targetKind,
        )

    private fun folder(name: String) = entry(name, ModeBits.EntryKind.DIRECTORY)

    private fun names(rows: List<PrivilegedFiles.RichEntry>) = rows.map { it.name.display }

    @Test
    fun `folders come first in either direction and names ignore case`() {
        val entries = listOf(entry("beta.txt"), folder("Zoo"), entry("Alpha.txt"), folder("apps"))
        assertEquals(listOf("apps", "Zoo", "Alpha.txt", "beta.txt"), names(DirectoryView().rowsOf(entries)))
        assertEquals(
            listOf("Zoo", "apps", "beta.txt", "Alpha.txt"),
            names(DirectoryView(descending = true).rowsOf(entries)),
        )
    }

    @Test
    fun `a link to a folder is listed as one and a broken link is not`() {
        val link = ModeBits.EntryKind.SYMLINK
        val entries =
            listOf(
                entry("a.txt"),
                entry("sdcard", link, targetKind = ModeBits.EntryKind.DIRECTORY),
                entry("broken", link),
            )
        assertEquals(listOf("sdcard", "a.txt", "broken"), names(DirectoryView().rowsOf(entries)))
    }

    @Test
    fun `size, time and extension decide before the name`() {
        val entries =
            listOf(
                entry("b.zip", size = 1L, modified = 30L),
                entry("a.txt", size = 1L, modified = 20L),
                entry("c.apk", size = 9L, modified = 10L),
            )
        assertEquals(listOf("a.txt", "b.zip", "c.apk"), names(DirectoryView(DirectoryView.Sort.SIZE).rowsOf(entries)))
        assertEquals(
            listOf("c.apk", "a.txt", "b.zip"),
            names(DirectoryView(DirectoryView.Sort.MODIFIED).rowsOf(entries)),
        )
        assertEquals(
            listOf("c.apk", "a.txt", "b.zip"),
            names(DirectoryView(DirectoryView.Sort.EXTENSION).rowsOf(entries)),
        )
    }

    @Test
    fun `hidden files are shown on request`() {
        val entries = listOf(entry(".nomedia"), entry("Notes.txt"), entry("photo.png"))
        assertEquals(listOf("Notes.txt", "photo.png"), names(DirectoryView().rowsOf(entries)))
        assertEquals(
            listOf(".nomedia", "Notes.txt", "photo.png"),
            names(DirectoryView(showHidden = true).rowsOf(entries)),
        )
    }

    @Test
    fun `pages of a long folder cost one reading of it until it is refreshed`() {
        var readings = 0
        val pages =
            DirectoryPages(serverNow = { null }) {
                readings++
                PrivilegedFiles.RichListing(List(9_000) { i -> entry("file-%05d".format(i)) }, truncated = false)
            }
        val middle = pages.page("/many", DirectoryView(), offset = 4_000, limit = 256, refresh = false)
        assertEquals(9_000, middle.total)
        assertEquals("file-04000", middle.entries.first().name.display)
        assertEquals(256, middle.entries.size)

        val end = pages.page("/many", DirectoryView(descending = true), offset = 8_990, limit = 256, refresh = false)
        assertEquals(10, end.entries.size)
        assertEquals("file-00000", end.entries.last().name.display)
        assertEquals(1, readings)

        pages.page("/many", DirectoryView(), offset = 0, limit = 1, refresh = true)
        assertEquals(2, readings)
    }

    @Test
    fun `what one server read is not shown under another`() {
        var server = "root"
        val pages =
            DirectoryPages(serverNow = { server }) {
                PrivilegedFiles.RichListing(listOf(entry("read by $server")), truncated = false)
            }
        fun shown() = names(pages.page("/data/data", DirectoryView(), offset = 0, limit = 9, refresh = false).entries)
        assertEquals(listOf("read by root"), shown())
        server = "shell"
        assertEquals(listOf("read by shell"), shown())
    }

    @Test
    fun `an offset past the end of a folder that shrank is an empty page and not an error`() {
        val pages =
            DirectoryPages(serverNow = { null }) {
                PrivilegedFiles.RichListing(listOf(entry("only")), truncated = false)
            }
        val page = pages.page("/few", DirectoryView(), offset = 4_000, limit = 256, refresh = true)
        assertEquals(0, page.entries.size)
        assertEquals(1, page.offset)
        assertEquals(1, page.total)
    }
}
