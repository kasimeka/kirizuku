package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class ShellTest {

    @Test
    fun `shellQuote wraps plain text`() {
        assertEquals("'hello'", shellQuote("hello"))
    }

    @Test
    fun `shellQuote preserves spaces and metacharacters`() {
        assertEquals("'/sdcard/My Files/a;b\$c'", shellQuote("/sdcard/My Files/a;b\$c"))
    }

    @Test
    fun `shellQuote escapes embedded single quotes`() {
        assertEquals("'it'\\''s'", shellQuote("it's"))
    }

    @Test
    fun `shellQuote handles empty string`() {
        assertEquals("''", shellQuote(""))
    }
}
