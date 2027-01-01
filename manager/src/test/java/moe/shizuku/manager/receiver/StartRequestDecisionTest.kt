package moe.shizuku.manager.receiver

import moe.shizuku.manager.log.StartTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who may start while another start is under way; see [decideStart]. */
class StartRequestDecisionTest {
    @Test
    fun `only the first asking of a start of the user ends a stop`() {
        assertTrue(endsStop(isUsers = true, isMadeAgain = false))
        assertFalse("the user may have stopped since", endsStop(isUsers = true, isMadeAgain = true))
        assertFalse(endsStop(isUsers = false, isMadeAgain = false))
    }

    @Test
    fun `a refused root is asked for again by the user and once after the unlock, and by nothing else`() {
        fun asking(wasRefused: Boolean) =
            StartTrigger.entries.filter { mayAskForRoot(it.isUsers, it.followsUnlock, wasRefused) }
        assertEquals(StartTrigger.entries, asking(wasRefused = false))
        assertEquals(
            listOf(
                StartTrigger.LOCKED_START_FAILED,
                StartTrigger.LOCKED_START_STALLED,
                StartTrigger.MANUAL_START,
                StartTrigger.PAIRING_ACCESSIBILITY,
                StartTrigger.USER_UNLOCKED,
            ),
            asking(wasRefused = true),
        )
        assertTrue("a tap", mayAskForRoot(isUsers = true, followsUnlock = false, wasRefused = true))
    }

    @Test
    fun `in another user of the phone only what starts by itself is left to the main user`() {
        assertFalse(isServed(isRunning = false, isUsers = true, isMainUser = false))
        assertTrue(isServed(isRunning = false, isUsers = false, isMainUser = false))
        assertFalse(isServed(isRunning = false, isUsers = false, isMainUser = true))
        assertTrue(isServed(isRunning = true, isUsers = true, isMainUser = false))
    }

    @Test
    fun `a plain start during another one joins it`() {
        assertEquals(
            StartDecision.JOIN_IN_FLIGHT,
            decideStart(binderAlive = false, forceStart = false, replacesInFlight = false, startInFlight = true),
        )
    }

    @Test
    fun `a forced start nobody tapped joins it too`() {
        assertEquals(
            StartDecision.JOIN_IN_FLIGHT,
            decideStart(binderAlive = false, forceStart = true, replacesInFlight = false, startInFlight = true),
        )
    }

    @Test
    fun `a restart somebody tapped replaces it`() {
        assertEquals(
            StartDecision.START,
            decideStart(binderAlive = false, forceStart = true, replacesInFlight = true, startInFlight = true),
        )
    }

    @Test
    fun `a start somebody tapped replaces it without a restart`() {
        assertEquals(
            StartDecision.START,
            decideStart(binderAlive = false, forceStart = false, replacesInFlight = true, startInFlight = true),
        )
    }

    @Test
    fun `a running server ignores a plain start`() {
        assertEquals(
            StartDecision.IGNORE_RUNNING,
            decideStart(binderAlive = true, forceStart = false, replacesInFlight = true, startInFlight = true),
        )
    }

    @Test
    fun `a start with nothing in flight goes ahead`() {
        assertEquals(
            StartDecision.START,
            decideStart(binderAlive = false, forceStart = false, replacesInFlight = false, startInFlight = false),
        )
        assertEquals(
            StartDecision.START,
            decideStart(binderAlive = true, forceStart = true, replacesInFlight = false, startInFlight = false),
        )
    }

    @Test
    fun `a boot request during a start from the unlock joins it`() {
        // Unlock comes first and BOOT_COMPLETED a few seconds later, both unattended and unforced.
        // The second must find the first in flight; so must the binder request and the watchdog.
        for (forced in listOf(false, true)) {
            assertEquals(
                StartDecision.JOIN_IN_FLIGHT,
                decideStart(binderAlive = false, forceStart = forced, replacesInFlight = false, startInFlight = true),
            )
        }
    }

    @Test
    fun `a start before the unlock that can be made without WorkManager is made in the service`() {
        assertEquals(
            StartDecision.START_LOCKED,
            decideStart(
                binderAlive = false,
                forceStart = false,
                replacesInFlight = false,
                startInFlight = false,
                unlock = LOCKED_STARTABLE,
            ),
        )
    }

    @Test
    fun `a start before the unlock that needs WorkManager waits for the unlock`() {
        assertEquals(
            StartDecision.DEFER_UNTIL_UNLOCK,
            decideStart(
                binderAlive = false,
                forceStart = false,
                replacesInFlight = false,
                startInFlight = false,
                unlock = LOCKED,
            ),
        )
    }

    @Test
    fun `a binder request before the unlock joins the start the service has under way`() {
        // A request that reached WorkManager here would take the process down.
        assertEquals(
            StartDecision.JOIN_IN_FLIGHT,
            decideStart(
                binderAlive = false,
                forceStart = false,
                replacesInFlight = false,
                startInFlight = true,
                unlock = LOCKED_STARTABLE,
            ),
        )
    }

    @Test
    fun `a running server is not started again whether or not the phone is unlocked`() {
        assertEquals(
            StartDecision.IGNORE_RUNNING,
            decideStart(
                binderAlive = true,
                forceStart = false,
                replacesInFlight = false,
                startInFlight = false,
                unlock = LOCKED_STARTABLE,
            ),
        )
    }
}
