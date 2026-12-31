package moe.shizuku.manager.receiver

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.UPGRADE_END_MS_MAX

class UpgradeLooksTest {
    /** How long after the update a server that ends at [endsAtMs] is found down; null when it never is. */
    private fun foundDownAtMs(endsAtMs: Long): Long? = runBlocking {
        var nowMs = 0L
        val down = isDownAtALook(UPGRADE_LOOKS_MS, isUp = { nowMs < endsAtMs }, wait = { nowMs += it })
        nowMs.takeIf { down }
    }

    @Test
    fun `a server that is already gone is found without the wait for the old one`() {
        assertEquals(2500L, foundDownAtMs(endsAtMs = 1000))
    }

    @Test
    fun `an old server that gave up on its replacement is found down`() {
        assertTrue(foundDownAtMs(endsAtMs = UPGRADE_END_MS_MAX) != null)
    }

    @Test
    fun `a server that stays is left alone, within the time Android gives a broadcast`() {
        assertEquals(null, foundDownAtMs(endsAtMs = Long.MAX_VALUE))
        assertTrue(UPGRADE_LOOKS_MS.last() < 10_000)
    }
}
