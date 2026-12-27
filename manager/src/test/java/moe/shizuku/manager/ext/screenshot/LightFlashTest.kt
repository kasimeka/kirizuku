package moe.shizuku.manager.ext.screenshot

import org.junit.Assert.assertEquals
import org.junit.Test

class LightFlashTest {
    @Test
    fun `the name is in the middle, and as large however the phone is held`() {
        assertEquals(NameBounds(leftPx = 216, topPx = 1119, widthPx = 648, heightPx = 162), nameBounds(1080, 2400))
        assertEquals(NameBounds(leftPx = 876, topPx = 459, widthPx = 648, heightPx = 162), nameBounds(2400, 1080))
    }
}
