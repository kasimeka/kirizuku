package moe.shizuku.manager.ext.screenshot

import org.junit.Assert.assertEquals
import org.junit.Test

class LightFlashTest {
    @Test
    fun `the name is in the middle, and as large however the phone is held`() {
        assertEquals(NameBounds(leftPx = 180, topPx = 1080, widthPx = 720, heightPx = 240), nameBounds(1080, 2400))
        assertEquals(NameBounds(leftPx = 840, topPx = 420, widthPx = 720, heightPx = 240), nameBounds(2400, 1080))
    }
}
