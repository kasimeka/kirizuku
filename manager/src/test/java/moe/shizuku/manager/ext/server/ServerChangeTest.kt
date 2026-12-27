package moe.shizuku.manager.ext.server

import moe.shizuku.manager.ext.manifest.ServerEvent
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerChangeTest {
    @Test
    fun `every change that means something has its event`() {
        val expected =
            mapOf(
                (State.STOPPED to State.STARTING) to ServerEvent.STARTING,
                (State.CRASHED to State.STARTING) to ServerEvent.STARTING,
                (State.STARTING to State.RUNNING) to ServerEvent.STARTED,
                (State.STOPPED to State.RUNNING) to ServerEvent.STARTED,
                (State.CRASHED to State.RUNNING) to ServerEvent.STARTED,
                (State.EXITING to State.RUNNING) to ServerEvent.STARTED,
                (State.STARTING to State.STOPPED) to ServerEvent.START_FAILED,
                (State.RUNNING to State.STOPPING) to ServerEvent.STOPPING,
                (State.STOPPING to State.STOPPED) to ServerEvent.STOPPED,
                (State.EXITING to State.STOPPED) to ServerEvent.STOPPED,
                (State.PORT_CLOSING to State.STOPPED) to ServerEvent.STOPPED,
                (State.RUNNING to State.CRASHED) to ServerEvent.CRASHED,
            )
        assertEquals(expected, expected.mapValues { (states, _) -> serverEvent(states.first, states.second) })
    }

    @Test
    fun `what comes to nothing is not told`() {
        assertNull("a port that closes", serverEvent(State.RUNNING, State.PORT_CLOSING))
        assertNull("a server that outlived it", serverEvent(State.PORT_CLOSING, State.RUNNING))
        assertNull("a server that is replaced", serverEvent(State.RUNNING, State.STARTING))
        assertNull("the exit after stopping", serverEvent(State.STOPPING, State.EXITING))
        assertNull("a crash that settles", serverEvent(State.CRASHED, State.STOPPED))
    }

    @Test
    fun `a server that an extension knows of has not started again`() {
        val heard = Heard(ServerEvent.STARTED, "7:100")
        assertFalse(isNews(ServerEvent.STARTED, "7:100", heard))
        assertTrue("another server", isNews(ServerEvent.STARTED, "7:200", heard))
        assertTrue("one that could not be asked", isNews(ServerEvent.STARTED, null, Heard(ServerEvent.STARTED, null)))
        assertTrue("nothing heard yet", isNews(ServerEvent.STARTED, "7:100", null))
        assertTrue("any other event", isNews(ServerEvent.STOPPING, "7:100", heard))
    }

    @Test
    fun `an extension that last heard of a server learns that it is gone`() {
        listOf(ServerEvent.STARTING, ServerEvent.STARTED, ServerEvent.STOPPING).forEach {
            assertEquals("after $it", ServerEvent.STOPPED, missed(State.STOPPED, Heard(it, null))?.event)
        }
        listOf(ServerEvent.START_FAILED, ServerEvent.STOPPED, ServerEvent.CRASHED).forEach {
            assertNull("after $it", missed(State.STOPPED, Heard(it, null)))
        }
        assertNull("nothing heard yet", missed(State.STOPPED, null))
    }

    @Test
    fun `a server found running is told as started, and one on its way is told by itself`() {
        assertEquals(ServerEvent.STARTED, missed(State.RUNNING, null)?.event)
        assertNull(missed(State.STARTING, Heard(ServerEvent.STOPPED, null)))
    }

    @Test
    fun `what was heard is stored and read back`() {
        listOf(Heard(ServerEvent.STARTED, "7:100"), Heard(ServerEvent.START_FAILED, null)).forEach {
            assertEquals(it, Heard.of(it.stored()))
        }
        assertNull(Heard.of("gone 7:100"))
    }
}
