package moe.shizuku.manager.ext.screenshot

import java.nio.ByteBuffer

internal data class PngSize(val widthPx: Int, val heightPx: Int)

/** The fixed first and last bytes of a PNG file: signature and header chunk, and the empty chunk that closes it. */
internal object Png {
    const val HEAD_BYTES = 24
    private const val WIDTH_AT = 16
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val END = byteArrayOf(0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    val END_BYTES = END.size

    /** Null when [head] does not start a PNG. */
    fun size(head: ByteArray): PngSize? {
        if (head.size < HEAD_BYTES || !SIGNATURE.contentEquals(head.copyOf(SIGNATURE.size))) return null
        val sizes = ByteBuffer.wrap(head, WIDTH_AT, HEAD_BYTES - WIDTH_AT)
        return PngSize(sizes.getInt(), sizes.getInt()).takeIf { it.widthPx > 0 && it.heightPx > 0 }
    }

    fun isEnd(tail: ByteArray): Boolean = END.contentEquals(tail)
}
