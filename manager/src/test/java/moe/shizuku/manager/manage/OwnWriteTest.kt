package moe.shizuku.manager.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OwnWriteTest {
    private fun afterNews(vararg atMs: Long): Boolean? =
        OwnWrite().run {
            val _ = write(isOn = true, nowMs = 0) { true }
            atMs.forEach(::settingChanged)
            isOn
        }

    @Test
    fun `the news of a write, which comes late to an app in the background, leaves it known`() {
        assertEquals(true, afterNews())
        assertEquals(true, afterNews(50))
        assertEquals(true, afterNews(10_500))
    }

    @Test
    fun `a second change is somebody else's, however soon`() {
        assertEquals("Android puts wireless debugging back at once without Wi-Fi", null, afterNews(50, 150))
        assertEquals(null, afterNews(50, 60_000))
    }

    @Test fun `news long after a write says nothing about it`() = assertEquals(null, afterNews(60_000))

    @Test
    fun `news while a write is refused is of somebody else's change`() {
        val own = OwnWrite()
        val _ =
            own.write(isOn = true, nowMs = 0) {
                own.settingChanged(1)
                false
            }
        assertEquals(null, own.isOn)
    }

    @Test
    fun `a write that changes nothing has no news of its own`() {
        val own = OwnWrite()
        repeat(2) {
            val _ = own.write(isOn = true, nowMs = 0) { true }
            own.settingChanged(50)
        }
        assertEquals(null, own.isOn)
    }

    @Test
    fun `news that comes before the write returns is its own`() {
        val own = OwnWrite()
        val _ =
            own.write(isOn = false, nowMs = 0) {
                own.settingChanged(1)
                true
            }
        assertEquals(false, own.isOn)
    }

    @Test
    fun `a write that Android refuses leaves what was there`() {
        val own = OwnWrite()
        val _ = own.write(isOn = true, nowMs = 0) { true }
        assertFalse(own.write(isOn = false, nowMs = 1) { false })
        assertEquals(true, own.isOn)
    }
}
