package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test

class EarlyTapTest {
    @Test
    fun `a tap counts once the prompt was there for 600 ms`() {
        val shownAtMs = 5_000L
        assertEquals(
            listOf(0L to true, 599L to true, 600L to false, 60_000L to false),
            listOf(0L, 599L, 600L, 60_000L).map { it to isTooEarly(shownAtMs, tappedAtMs = shownAtMs + it) },
        )
    }
}
