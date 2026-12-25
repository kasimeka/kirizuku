package moe.shizuku.manager.ext.vm

import java.nio.charset.StandardCharsets

data class VmLimits(
    val bytesMax: Long,
    val instructionsMax: Long,
) {
    init {
        require(bytesMax > 0L) { "bytesMax must be positive" }
        require(instructionsMax >= 0L) { "instructionsMax must be non-negative" }
    }

    companion object {
        val MANIFEST = VmLimits(bytesMax = 256L * 1024L, instructionsMax = 50_000L)
        val SCREEN_UI = VmLimits(bytesMax = 8L * 1024L * 1024L, instructionsMax = 2_000_000L)
        val HEADLESS = VmLimits(bytesMax = 2L * 1024L * 1024L, instructionsMax = 500_000L)
    }
}

data class VmStats(
    val bytesUsed: Long,
    val bytesPeak: Long,
    val bytesMax: Long,
    val instructionsUsed: Long,
)

sealed interface LuaError {
    val message: String

    data class MemoryLimit(override val message: String) : LuaError

    data class SyntaxError(override val message: String) : LuaError

    data class RuntimeError(override val message: String) : LuaError

    data class BudgetExceeded(override val message: String) : LuaError

    data class CodecError(override val message: String) : LuaError

    data class BytecodeForbidden(override val message: String) : LuaError
}

sealed interface LuaResult<out T> {
    data class Ok<T>(val value: T) : LuaResult<T>

    data class Err(val error: LuaError) : LuaResult<Nothing>
}

/**
 * Sandboxed Lua 5.4.9 VM instance. Not thread-safe: confine each instance to one thread or coroutine dispatcher.
 */
class LuaVm(limits: VmLimits) : AutoCloseable {
    private var handle: Long = NativeLuaVm.nativeCreate(limits.bytesMax, limits.instructionsMax)

    init {
        check(handle != 0L) { "failed to allocate Lua VM" }
    }

    fun loadChunk(name: String, source: String): LuaResult<Unit> {
        checkOpen()
        val framed = NativeLuaVm.nativeLoadChunk(handle, name, source.toByteArray(StandardCharsets.UTF_8))
        return if (framed == null) {
            LuaResult.Ok(Unit)
        } else if (framed.isEmpty()) {
            LuaResult.Err(LuaError.RuntimeError("empty native response"))
        } else {
            val status = framed[0].toInt() and BYTE_MASK
            val msg = String(framed, 1, framed.size - 1, StandardCharsets.UTF_8)
            LuaResult.Err(errorFromStatus(status, msg))
        }
    }

    fun call(
        functionName: String,
        arg: LuaValue? = null,
        hostCall: ((slice: String, method: String, args: LuaValue) -> LuaValue)? = null,
    ): LuaResult<LuaValue> {
        checkOpen()
        val argsTlv = if (arg == null) ByteArray(0) else LuaTlv.encode(arg)
        val bridge =
            hostCall?.let { callback ->
                object : HostBridge {
                    override fun invoke(slice: String, method: String, argsTlv: ByteArray): ByteArray {
                        val decoded = LuaTlv.decode(argsTlv)
                        val result = callback(slice, method, decoded)
                        return LuaTlv.encode(result)
                    }
                }
            }
        val framed = NativeLuaVm.nativeCall(handle, functionName, argsTlv, bridge)
        if (framed.isEmpty()) {
            return LuaResult.Err(LuaError.RuntimeError("empty native response"))
        }
        val status = framed[0].toInt() and BYTE_MASK
        val payload = framed.copyOfRange(1, framed.size)
        return if (status == STATUS_OK) {
            try {
                LuaResult.Ok(LuaTlv.decode(payload))
            } catch (e: LuaTlv.CodecException) {
                LuaResult.Err(LuaError.CodecError(e.message ?: "invalid return TLV"))
            }
        } else {
            val msg = String(payload, StandardCharsets.UTF_8)
            LuaResult.Err(errorFromStatus(status, msg))
        }
    }

    fun stats(): VmStats {
        checkOpen()
        val raw = checkNotNull(NativeLuaVm.nativeStats(handle)) { "nativeStats returned null" }
        return VmStats(
            bytesUsed = raw[0],
            bytesPeak = raw[1],
            bytesMax = raw[2],
            instructionsUsed = raw[3],
        )
    }

    override fun close() {
        val current = handle
        if (current != 0L) {
            handle = 0L
            NativeLuaVm.nativeDestroy(current)
        }
    }

    private fun checkOpen() {
        check(handle != 0L) { "LuaVm is closed" }
    }

    private fun errorFromStatus(status: Int, message: String): LuaError =
        when (status) {
            STATUS_ERR_MEMORY -> LuaError.MemoryLimit(message)
            STATUS_ERR_SYNTAX -> LuaError.SyntaxError(message)
            STATUS_ERR_BUDGET -> LuaError.BudgetExceeded(message)
            STATUS_ERR_CODEC -> LuaError.CodecError(message)
            STATUS_ERR_BYTECODE -> LuaError.BytecodeForbidden(message)
            else -> LuaError.RuntimeError(message)
        }

    private companion object {
        const val BYTE_MASK = 0xFF
        const val STATUS_OK = 0
        const val STATUS_ERR_MEMORY = 1
        const val STATUS_ERR_SYNTAX = 2
        const val STATUS_ERR_BUDGET = 4
        const val STATUS_ERR_CODEC = 5
        const val STATUS_ERR_BYTECODE = 6
    }
}
