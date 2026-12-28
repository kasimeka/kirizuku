package moe.shizuku.manager.ext.store

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.UiPickerRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSessionsTest {
    private class Page : AutoCloseable {
        var isClosed = false

        override fun close() {
            isClosed = true
        }
    }

    private val files = requireNotNull(ExtensionId.parse("files"))
    private val other = requireNotNull(ExtensionId.parse("other"))
    private val pages = List(3) { Page() }
    private val sessions =
        OpenSessions<Page>().apply {
            add(files, pages[0])
            add(files, pages[1])
            add(other, pages[2])
        }

    @Test
    fun `turning an extension off closes every page of it, and no other`() {
        sessions.close(files)
        assertEquals(listOf(true, true, false), pages.map { it.isClosed })
    }

    @Test
    fun `a restore closes every page`() {
        sessions.closeAll()
        assertTrue(pages.all { it.isClosed })
    }

    @Test
    fun `a page that was left is not the last while another is open`() {
        assertFalse(sessions.remove(files, pages[0]))
        assertTrue(sessions.remove(files, pages[1]))
    }

    @Test
    fun `a rotation does not open a picker again, and the next request opens its own`() {
        val picker = OpenedPicker()
        val first = UiPickerRequest.OpenDocument(listOf("a/a"), number = 1)
        assertEquals(
            listOf(true, false, true),
            listOf(first, first.copy(), first.copy(number = 2)).map(picker::opens),
        )
    }
}
