package moe.shizuku.manager.adb

import java.io.DataInput
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA

class AdbMessage(val command: Int, val arg0: Int, private val arg1: Int, val data: ByteArray = EMPTY) {

    constructor(
        command: Int,
        arg0: Int,
        arg1: Int,
        data: String,
    ) : this(command, arg0, arg1, "$data\u0000".toByteArray())

    init {
        require(data.size <= A_MAXDATA) { "an ADB payload is at most $A_MAXDATA bytes, not ${data.size}" }
    }

    fun toByteArray(): ByteArray =
        ByteBuffer.allocate(HEADER_LENGTH + data.size)
            .apply {
                order(ByteOrder.LITTLE_ENDIAN)
                putInt(command)
                putInt(arg0)
                putInt(arg1)
                putInt(data.size)
                putInt(checksum(data))
                putInt(command.inv())
                put(data)
            }
            .array()

    companion object {
        const val HEADER_LENGTH = 24

        private val EMPTY = ByteArray(0)
    }
}

/** What adbd calls the data's crc32, which is the sum of its bytes. */
internal fun checksum(data: ByteArray): Int = data.sumOf { it.toUByte().toInt() }

internal enum class FrameProblem {
    BAD_MAGIC,
    LENGTH_OUT_OF_RANGE,
    BAD_CHECKSUM,
}

/** A frame that is not one, which ends the connection like a closed one. */
internal class AdbFrameException(val problem: FrameProblem) : IOException("bad ADB frame: $problem")

/**
 * Reads one frame from [input], with its header read into [header]. The magic and the length are checked before the
 * payload is allocated, so a garbage stream fails fast and a huge length cannot run the app out of memory; the checksum
 * is checked once the payload is in. A stream that ends early throws [java.io.EOFException].
 */
internal fun readFrame(input: DataInput, header: ByteArray): AdbMessage {
    require(header.size == AdbMessage.HEADER_LENGTH) { "the header buffer is ${AdbMessage.HEADER_LENGTH} bytes" }
    input.readFully(header)
    val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val command = fields.int
    val arg0 = fields.int
    val arg1 = fields.int
    val length = fields.int
    val sum = fields.int
    val magic = fields.int

    headerProblem(command, length, magic)?.let { throw AdbFrameException(it) }
    val data = ByteArray(length).also(input::readFully)
    if (sum != checksum(data)) throw AdbFrameException(FrameProblem.BAD_CHECKSUM)
    return AdbMessage(command, arg0, arg1, data)
}

private fun headerProblem(command: Int, length: Int, magic: Int): FrameProblem? =
    when {
        magic != command.inv() -> FrameProblem.BAD_MAGIC
        // The wire's uint32 reads as a negative Int above Int.MAX_VALUE, which is out of range too.
        length !in 0..A_MAXDATA -> FrameProblem.LENGTH_OUT_OF_RANGE
        else -> null
    }
