package moe.shizuku.manager.ext.vm

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** Binary TLV codec matching `manager/src/main/rust/lua/cshim/kiri_lua_shim.c` byte-for-byte. */
object LuaTlv {
    private const val TAG_NIL: Int = 0
    private const val TAG_FALSE: Int = 1
    private const val TAG_TRUE: Int = 2
    private const val TAG_INT64: Int = 3
    private const val TAG_F64: Int = 4
    private const val TAG_STR: Int = 5
    private const val TAG_BYTES: Int = 6
    private const val TAG_ARRAY: Int = 7
    private const val TAG_MAP: Int = 8

    const val DEPTH_MAX: Int = 32
    const val NODES_MAX: Int = 65_536
    const val BYTES_MAX: Int = 4 * 1024 * 1024

    private const val INT64_BYTES: Int = 8
    private const val UINT32_BYTES: Int = 4
    private const val BYTE_MASK: Int = 0xFF
    private const val LONG_BYTE_MASK: Long = 0xFFL
    private const val BITS_PER_BYTE: Int = 8

    class CodecException(message: String) : IllegalArgumentException(message)

    fun encode(value: LuaValue): ByteArray {
        val out = ByteArrayOutputStream(64)
        val counter = Counter()
        writeValue(out, value, counter, depth = 0)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): LuaValue {
        if (bytes.size > BYTES_MAX) {
            throw CodecException("TLV payload exceeds $BYTES_MAX bytes")
        }
        val reader = Reader(bytes)
        val counter = Counter()
        val value = readValue(reader, counter, depth = 0)
        if (reader.remaining() != 0) {
            throw CodecException("trailing ${reader.remaining()} bytes in TLV payload")
        }
        return value
    }

    private class Counter {
        var nodes: Int = 0

        fun next() {
            nodes++
            if (nodes > NODES_MAX) {
                throw CodecException("TLV node count exceeds $NODES_MAX")
            }
        }
    }

    private fun checkSize(out: ByteArrayOutputStream, extra: Int) {
        if (extra > BYTES_MAX || out.size() > BYTES_MAX - extra) {
            throw CodecException("TLV payload exceeds $BYTES_MAX bytes")
        }
    }

    private fun writeU32Le(out: ByteArrayOutputStream, value: Int) {
        checkSize(out, UINT32_BYTES)
        out.write(value and BYTE_MASK)
        out.write((value ushr BITS_PER_BYTE) and BYTE_MASK)
        out.write((value ushr (BITS_PER_BYTE * 2)) and BYTE_MASK)
        out.write((value ushr (BITS_PER_BYTE * 3)) and BYTE_MASK)
    }

    private fun writeU64Le(out: ByteArrayOutputStream, value: Long) {
        checkSize(out, INT64_BYTES)
        for (i in 0 until INT64_BYTES) {
            out.write(((value ushr (i * BITS_PER_BYTE)) and LONG_BYTE_MASK).toInt())
        }
    }

    private fun writeValue(out: ByteArrayOutputStream, value: LuaValue, counter: Counter, depth: Int) {
        if (depth > DEPTH_MAX) {
            throw CodecException("TLV nesting depth exceeds $DEPTH_MAX")
        }
        counter.next()
        when (value) {
            LuaValue.Nil -> {
                checkSize(out, 1)
                out.write(TAG_NIL)
            }
            is LuaValue.Bool -> {
                checkSize(out, 1)
                out.write(if (value.value) TAG_TRUE else TAG_FALSE)
            }
            is LuaValue.IntVal -> {
                checkSize(out, 1 + INT64_BYTES)
                out.write(TAG_INT64)
                writeU64Le(out, value.value)
            }
            is LuaValue.DoubleVal -> {
                checkSize(out, 1 + INT64_BYTES)
                out.write(TAG_F64)
                writeU64Le(out, java.lang.Double.doubleToRawLongBits(value.value))
            }
            is LuaValue.Str -> {
                val utf8 = value.value.toByteArray(StandardCharsets.UTF_8)
                checkSize(out, 1 + UINT32_BYTES + utf8.size)
                out.write(TAG_STR)
                writeU32Le(out, utf8.size)
                out.write(utf8)
            }
            is LuaValue.Bytes -> {
                checkSize(out, 1 + UINT32_BYTES + value.value.size)
                out.write(TAG_BYTES)
                writeU32Le(out, value.value.size)
                out.write(value.value)
            }
            is LuaValue.Array -> {
                if (value.items.size > NODES_MAX) {
                    throw CodecException("TLV array exceeds $NODES_MAX items")
                }
                checkSize(out, 1 + UINT32_BYTES)
                out.write(TAG_ARRAY)
                writeU32Le(out, value.items.size)
                value.items.forEach { writeValue(out, it, counter, depth + 1) }
            }
            is LuaValue.MapVal -> {
                if (value.entries.size > NODES_MAX) {
                    throw CodecException("TLV map exceeds $NODES_MAX entries")
                }
                checkSize(out, 1 + UINT32_BYTES)
                out.write(TAG_MAP)
                writeU32Le(out, value.entries.size)
                value.entries.forEach { (key, entryVal) ->
                    writeValue(out, LuaValue.Str(key), counter, depth + 1)
                    writeValue(out, entryVal, counter, depth + 1)
                }
            }
        }
    }

    private class Reader(private val data: ByteArray) {
        private var pos: Int = 0

        fun remaining(): Int = data.size - pos

        private fun require(n: Int) {
            if (n < 0 || remaining() < n) {
                throw CodecException("truncated TLV payload")
            }
        }

        fun readByte(): Int {
            require(1)
            return data[pos++].toInt() and BYTE_MASK
        }

        fun readU32Le(): Int {
            require(UINT32_BYTES)
            val b0 = data[pos].toInt() and BYTE_MASK
            val b1 = data[pos + 1].toInt() and BYTE_MASK
            val b2 = data[pos + 2].toInt() and BYTE_MASK
            val b3 = data[pos + 3].toInt() and BYTE_MASK
            pos += UINT32_BYTES
            return b0 or
                (b1 shl BITS_PER_BYTE) or
                (b2 shl (BITS_PER_BYTE * 2)) or
                (b3 shl (BITS_PER_BYTE * 3))
        }

        fun readU64Le(): Long {
            require(INT64_BYTES)
            var out = 0L
            for (i in 0 until INT64_BYTES) {
                out = out or ((data[pos + i].toLong() and LONG_BYTE_MASK) shl (i * BITS_PER_BYTE))
            }
            pos += INT64_BYTES
            return out
        }

        fun readBytes(n: Int): ByteArray {
            require(n)
            val slice = data.copyOfRange(pos, pos + n)
            pos += n
            return slice
        }
    }

    private fun readValue(reader: Reader, counter: Counter, depth: Int): LuaValue {
        if (depth > DEPTH_MAX) {
            throw CodecException("TLV nesting depth exceeds $DEPTH_MAX")
        }
        counter.next()
        return when (val tag = reader.readByte()) {
            TAG_NIL -> LuaValue.Nil
            TAG_FALSE -> LuaValue.Bool(false)
            TAG_TRUE -> LuaValue.Bool(true)
            TAG_INT64 -> LuaValue.IntVal(reader.readU64Le())
            TAG_F64 -> LuaValue.DoubleVal(java.lang.Double.longBitsToDouble(reader.readU64Le()))
            TAG_STR -> {
                val len = reader.readU32Le()
                if (len < 0 || len > BYTES_MAX) throw CodecException("TLV string length out of bounds: $len")
                LuaValue.Str(String(reader.readBytes(len), StandardCharsets.UTF_8))
            }
            TAG_BYTES -> {
                val len = reader.readU32Le()
                if (len < 0 || len > BYTES_MAX) throw CodecException("TLV bytes length out of bounds: $len")
                LuaValue.Bytes(reader.readBytes(len))
            }
            TAG_ARRAY -> {
                val count = reader.readU32Le()
                if (count < 0 || count > NODES_MAX) throw CodecException("TLV array count out of bounds: $count")
                val items = ArrayList<LuaValue>(count)
                repeat(count) { items.add(readValue(reader, counter, depth + 1)) }
                LuaValue.Array(items)
            }
            TAG_MAP -> {
                val count = reader.readU32Le()
                if (count < 0 || count > NODES_MAX) throw CodecException("TLV map count out of bounds: $count")
                val map = LinkedHashMap<String, LuaValue>(count)
                repeat(count) {
                    val key = readValue(reader, counter, depth + 1)
                    val value = readValue(reader, counter, depth + 1)
                    val keyStr =
                        when (key) {
                            is LuaValue.Str -> key.value
                            is LuaValue.IntVal -> key.value.toString()
                            is LuaValue.Bool -> key.value.toString()
                            else -> throw CodecException("unsupported TLV map key: $key")
                        }
                    map[keyStr] = value
                }
                LuaValue.MapVal(map)
            }
            else -> throw CodecException("unknown TLV tag: $tag")
        }
    }
}
