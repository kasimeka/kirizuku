package moe.shizuku.manager.ext.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightSweepTest {
    @Test
    fun `the band starts above the screen, only goes down, and ends below it`() {
        val tops = (0L..1_000L).mapNotNull { bandTopPx(it, screenPx = 2_400, bandPx = 800) }

        assertEquals(-800f, tops.first(), 0f)
        assertEquals(2_400f, tops.last(), 0f)
        assertTrue(tops.zipWithNext().all { (before, after) -> after > before })
        assertNull(bandTopPx(1_000L, screenPx = 2_400, bandPx = 800))
    }
}
