package moe.shizuku.manager.adb

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA
import moe.shizuku.manager.adb.AdbProtocol.A_OKAY
import moe.shizuku.manager.adb.AdbProtocol.A_WRTE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The frame decoder over byte streams: what it reads, and what it refuses before allocating a payload. */
class AdbFrameTest {

    @Test
    fun `a good frame is read back as it was written`() {
        val written = AdbMessage(A_WRTE, 7, 9, byteArrayOf(1, 2, 3, -1))
        val read = read(written.toByteArray())
        assertEquals(A_WRTE, read.command)
        assertEquals(7, read.arg0)
        assertArrayEquals(byteArrayOf(1, 2, 3, -1), read.data)
    }

    @Test
    fun `an empty payload and a payload of the maximum are both frames`() {
        assertEquals(0, read(AdbMessage(A_OKAY, 1, 2).toByteArray()).data.size)
        assertEquals(A_MAXDATA, read(AdbMessage(A_WRTE, 1, 2, ByteArray(A_MAXDATA) { 7 }).toByteArray()).data.size)
    }

    @Test
    fun `frames follow one another on the stream`() {
        val stream = stream(AdbMessage(A_OKAY, 1, 2).toByteArray() + AdbMessage(A_WRTE, 3, 4, "hi").toByteArray())
        val header = ByteArray(AdbMessage.HEADER_LENGTH)
        assertEquals(A_OKAY, readFrame(stream, header).command)
        assertArrayEquals("hi\u0000".toByteArray(), readFrame(stream, header).data)
    }

    @Test
    fun `a bad magic is refused before the length is looked at`() {
        val bytes = header(A_WRTE, length = Int.MAX_VALUE, magic = A_WRTE)
        assertEquals(FrameProblem.BAD_MAGIC, problem(bytes))
    }

    @Test
    fun `a negative length is refused`() {
        assertEquals(FrameProblem.LENGTH_OUT_OF_RANGE, problem(header(A_WRTE, length = -1)))
    }

    @Test
    fun `a length over the maximum is refused without reading or allocating its payload`() {
        // No payload follows: a decoder that read on would end in EOFException instead.
        assertEquals(FrameProblem.LENGTH_OUT_OF_RANGE, problem(header(A_WRTE, length = A_MAXDATA + 1)))
        // Allocated, this would run the test out of memory.
        assertEquals(FrameProblem.LENGTH_OUT_OF_RANGE, problem(header(A_WRTE, length = Int.MAX_VALUE)))
    }

    @Test
    fun `a truncated payload ends the stream`() {
        val bytes = header(A_WRTE, length = 4, sum = 4) + byteArrayOf(1, 1)
        assertThrows(EOFException::class.java) { read(bytes) }
    }

    @Test
    fun `a truncated header ends the stream`() {
        assertThrows(EOFException::class.java) { read(ByteArray(AdbMessage.HEADER_LENGTH - 1)) }
    }

    @Test
    fun `a payload whose checksum does not match is refused`() {
        val bytes = header(A_WRTE, length = 2, sum = 5) + byteArrayOf(1, 1)
        assertEquals(FrameProblem.BAD_CHECKSUM, problem(bytes))
    }

    @Test
    fun `a payload over the maximum cannot be written either`() {
        assertThrows(IllegalArgumentException::class.java) { AdbMessage(A_WRTE, 1, 2, ByteArray(A_MAXDATA + 1)) }
    }

    private fun header(command: Int, length: Int, sum: Int = 0, magic: Int = command.inv()): ByteArray =
        ByteBuffer.allocate(AdbMessage.HEADER_LENGTH)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(1)
            .putInt(2)
            .putInt(length)
            .putInt(sum)
            .putInt(magic)
            .array()

    private fun stream(bytes: ByteArray) = DataInputStream(ByteArrayInputStream(bytes))

    private fun read(bytes: ByteArray): AdbMessage = readFrame(stream(bytes), ByteArray(AdbMessage.HEADER_LENGTH))

    private fun problem(bytes: ByteArray): FrameProblem =
        assertThrows(AdbFrameException::class.java) { read(bytes) }.problem
}
