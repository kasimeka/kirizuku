package moe.shizuku.manager.ext.app

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.FileHandler
import moe.shizuku.manager.ext.manifest.OpenAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenedFilesTest {
    private val installer =
        FileHandler(
            label = "Installer",
            actions = setOf(OpenAction.VIEW),
            mimeTypes = setOf("application/vnd.android.package-archive", "application/octet-stream"),
            extensions = setOf("apk", "xapk"),
        )

    private fun file(name: String, mimeType: String?) = OpenedFile("content://mail/$name", name, mimeType)

    @Test
    fun `a file of no particular type is taken by its name, and the rest are named as refused`() {
        val notes = file("notes.bin", "application/octet-stream")
        val packed = file("game.XAPK", "application/octet-stream")
        val typed = file("download", "application/vnd.android.package-archive")

        val opened = sortOpened(OpenAction.VIEW, listOf(notes, packed, typed), listOf(installer))

        assertEquals(OpenedFiles(OpenAction.VIEW, listOf(packed, typed), listOf("notes.bin")), opened)
    }

    @Test
    fun `what the handler does not say it does is refused`() {
        val apk = file("a.apk", "application/vnd.android.package-archive")

        assertEquals(
            OpenedFiles(OpenAction.SHARE, emptyList(), listOf("a.apk")),
            sortOpened(OpenAction.SHARE, listOf(apk), listOf(installer)),
        )
    }

    @Test
    fun `each extension gets its own files, once`() {
        val one = checkNotNull(ExtensionId.parse("inbox_one"))
        val two = checkNotNull(ExtensionId.parse("inbox_two"))
        val opened = OpenedFiles(OpenAction.VIEW, listOf(file("a.apk", null)), emptyList())

        OpenedInbox.put(one, opened)

        assertNull(OpenedInbox.take(two))
        assertEquals(opened, OpenedInbox.take(one))
        assertNull(OpenedInbox.take(one))
    }
}
