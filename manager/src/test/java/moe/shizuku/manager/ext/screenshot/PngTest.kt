package moe.shizuku.manager.ext.screenshot

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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

    @Test
    fun `copies a whole picture, however it arrives`() {
        listOf(1, 7, 12, 4_096).forEach { step ->
            val out = ByteArrayOutputStream()
            assertEquals(png.size.toLong(), copyToEnd(Slow(png, step), out))
            assertArrayEquals(png, out.toByteArray())
        }
    }

    @Test
    fun `refuses one that was cut off or is too large`() {
        assertThrows(IOException::class.java) {
            copyToEnd(ByteArrayInputStream(png.copyOf(png.size - 1)), ByteArrayOutputStream())
        }
        assertThrows(IOException::class.java) {
            copyToEnd(ByteArrayInputStream(png), ByteArrayOutputStream(), bytesMax = 20)
        }
    }
}
