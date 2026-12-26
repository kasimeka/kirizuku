package moe.shizuku.manager.toolbox.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the editor takes it writes back, so it may only take bytes that survive the trip. */
class EditableTextTest {
    @Test
    fun `UTF-8 text is editable and comes back as the same bytes`() {
        val bytes = "عربي 日本語 🎉\n".toByteArray()
        assertEquals(bytes.toList(), editableText(bytes)?.toByteArray()?.toList())
        assertEquals("", editableText(ByteArray(0)))
    }

    @Test
    fun `other encodings and binary files are not`() {
        assertNull(editableText("café".toByteArray(Charsets.ISO_8859_1)))
        assertNull(editableText(byteArrayOf('a'.code.toByte(), 0, 'b'.code.toByte())))
    }
}
