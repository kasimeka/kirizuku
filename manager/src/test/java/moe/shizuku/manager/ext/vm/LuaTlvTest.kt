package moe.shizuku.manager.ext.vm

import org.junit.Assert.assertEquals
import org.junit.Test

class LuaTlvTest {

    @Test
    fun `round trips every TLV value kind`() {
        val original =
            LuaValue.map(
                "nil" to LuaValue.Nil,
                "t" to LuaValue.Bool(true),
                "f" to LuaValue.Bool(false),
                "i" to LuaValue.IntVal(-9876543210123L),
                "d" to LuaValue.DoubleVal(3.141592653589793),
                "s" to LuaValue.Str("hello 世界"),
                "b" to LuaValue.Bytes(byteArrayOf(0, 1, 127, -128, -1)),
                "a" to LuaValue.array(LuaValue.of(1), LuaValue.of("two"), LuaValue.Bool(true)),
                "nested" to LuaValue.map("k" to LuaValue.of("v")),
            )
        val encoded = LuaTlv.encode(original)
        assertEquals(original, LuaTlv.decode(encoded))
    }

    @Test(expected = LuaTlv.CodecException::class)
    fun `rejects truncated payload`() {
        LuaTlv.decode(byteArrayOf(5, 4, 0, 0, 0, 'a'.code.toByte()))
    }

    @Test(expected = LuaTlv.CodecException::class)
    fun `rejects trailing bytes`() {
        LuaTlv.decode(byteArrayOf(0, 0))
    }

    @Test(expected = LuaTlv.CodecException::class)
    fun `rejects excessive nesting depth`() {
        var node: LuaValue = LuaValue.Nil
        repeat(LuaTlv.DEPTH_MAX + 2) { node = LuaValue.Array(listOf(node)) }
        LuaTlv.encode(node)
    }
}
