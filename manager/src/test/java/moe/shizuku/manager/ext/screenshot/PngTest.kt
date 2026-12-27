package moe.shizuku.manager.ext.screenshot

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PngTest {
    /** One white pixel. */
    private val png: ByteArray =
        Base64.getDecoder()
            .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAAAAAA6fptVAAAACklEQVR4nGP4DwABAQEAsTdT7wAAAABJRU5ErkJggg==")

    /** Gives [step] bytes at a time, as a pipe may. */
    private class Slow(private val bytes: ByteArray, private val step: Int) : InputStream() {
        private val source = ByteArrayInputStream(bytes)

        override fun read(): Int = source.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, minOf(len, step))
    }

    @Test
    fun `reads the size, and only from a PNG`() {
        assertEquals(PngSize(1, 1), Png.size(png))
        assertNull(Png.size("[Warning] Multiple displays were found".toByteArray()))
        assertNull(Png.size(png.copyOf(10)))
    }

    private fun whole(bytes: ByteArray, step: Int = 7, bytesMax: Long = 1_000, onClosed: () -> Unit = {}): WholePng {
        val source = Slow(bytes, step)
        val head = ByteArray(Png.HEAD_BYTES).also { DataInputStream(source).readFully(it) }
        return WholePng(head, source, bytesMax, onClosed)
    }

    @Test
    fun `gives the whole picture, however it arrives`() {
        listOf(1, 7, 12, 4_096).forEach { step -> assertArrayEquals(png, whole(png, step).readBytes()) }
    }

    @Test
    fun `fails at the end of one that was cut off, and on one that is too large`() {
        assertThrows(IOException::class.java) {
            val _ = whole(png.copyOf(png.size - 1)).readBytes()
        }
        assertThrows(IOException::class.java) {
            val _ = whole(png, bytesMax = 30).readBytes()
        }
    }

    @Test
    fun `tells once that it was closed`() {
        var closed = 0
        whole(png) { closed++ }
            .apply {
                close()
                close()
            }
        assertEquals(1, closed)
    }
}
