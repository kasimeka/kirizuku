package moe.shizuku.manager.service

import org.junit.Assert.assertEquals
import org.junit.Test

class LockedBootNextTest {

    @Test
    fun `without the watchdog a start before the unlock is one attempt`() {
        assertEquals(LockedBootNext.STOP, decideLockedBootNext(watchdog = false, userUnlocked = false, false))
        assertEquals(LockedBootNext.STOP, decideLockedBootNext(watchdog = false, userUnlocked = true, false))
    }

    @Test
    fun `with the watchdog it starts again until the unlock or the breaker`() {
        assertEquals(LockedBootNext.START_AGAIN, decideLockedBootNext(watchdog = true, userUnlocked = false, false))
        assertEquals(LockedBootNext.GIVE_UP, decideLockedBootNext(watchdog = true, userUnlocked = false, true))
        assertEquals(LockedBootNext.HAND_OVER, decideLockedBootNext(watchdog = true, userUnlocked = true, true))
    }
}
