package moe.shizuku.manager.ext.screenshot

import java.io.IOException
import java.io.InputStream

/**
 * A PNG of which [head] was read already and [rest] is to come. Its end is an error when it stops before its last chunk
 * or is over [bytesMax], so that nobody keeps half a picture.
 */
internal class WholePng(
    private val head: ByteArray,
    private val rest: InputStream,
    private val bytesMax: Long = PICTURE_BYTES_MAX,
    private val onClosed: () -> Unit,
) : InputStream() {
    private var headRead = 0
    private var total = 0L
    private val tail = ByteArray(Png.END_BYTES)
    private var isClosed = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toUByte().toInt()
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val count =
            if (headRead < head.size) {
                minOf(len, head.size - headRead).also { head.copyInto(b, off, headRead, headRead + it) }
            } else {
                rest.read(b, off, len)
            }
        if (count < 0) {
            if (!Png.isEnd(tail)) throw IOException("the picture was cut off after $total bytes")
            return -1
        }
        headRead = minOf(headRead + count, head.size)
        total += count
        if (total > bytesMax) throw IOException("the picture is larger than $bytesMax bytes")
        remember(b, off, count)
        return count
    }

    /** Keeps the last bytes in [tail], in place. */
    private fun remember(b: ByteArray, off: Int, count: Int) {
        val added = minOf(count, tail.size)
        tail.copyInto(tail, 0, added, tail.size)
        b.copyInto(tail, tail.size - added, off + count - added, off + count)
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        rest.use { onClosed() }
    }

    private companion object {
        const val PICTURE_BYTES_MAX = 128L * 1024 * 1024
    }
}
