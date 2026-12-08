package moe.shizuku.manager.service

import org.junit.Assert.assertEquals
import org.junit.Test

class LockedBootNextTest {

    private fun decide(
        watchdog: Boolean = true,
        manuallyStopped: Boolean = false,
        userUnlocked: Boolean = false,
        breakerOpened: Boolean = false,
    ) = decideLockedBootNext(watchdog, manuallyStopped, userUnlocked, breakerOpened)

    @Test
    fun `without the watchdog a start before the unlock is one attempt`() {
        assertEquals(LockedBootNext.STOP, decide(watchdog = false))
        assertEquals(LockedBootNext.STOP, decide(watchdog = false, userUnlocked = true))
    }

    @Test
    fun `a deliberate stop is not started again`() {
        assertEquals(LockedBootNext.STOPPED_DELIBERATELY, decide(manuallyStopped = true))
        assertEquals(LockedBootNext.STOPPED_DELIBERATELY, decide(watchdog = false, manuallyStopped = true))
    }

    @Test
    fun `with the watchdog it starts again until the unlock or the breaker`() {
        assertEquals(LockedBootNext.START_AGAIN, decide())
        assertEquals(LockedBootNext.GIVE_UP, decide(breakerOpened = true))
        assertEquals(LockedBootNext.HAND_OVER, decide(userUnlocked = true, breakerOpened = true))
    }
}
