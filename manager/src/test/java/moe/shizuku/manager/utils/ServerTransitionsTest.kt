package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerTransitionsTest {
    private fun State.after(input: ServerInput, ageMs: Long = 5_000): State =
        ServerMoment(this, sinceMs = 1_000, byUser = false).after(input, nowMs = 1_000 + ageMs).state

    private val gone = ServerInput.Polled(isAlive = false)
    private val alive = ServerInput.Polled(isAlive = true)

    @Test
    fun `a start is not over because nothing answers yet`() = assertEquals(State.STARTING, State.STARTING.after(gone))

    @Test
    fun `a start that nothing came of is over in the end`() =
        assertEquals(State.STOPPED, State.STARTING.after(gone, ageMs = STARTING_GRACE_MS))

    @Test
    fun `a server that answers is running, whatever was thought before`() =
        listOf(State.STARTING, State.STOPPED, State.CRASHED, State.RUNNING).forEach {
            assertEquals("from $it", State.RUNNING, it.after(alive))
        }

    @Test
    fun `a server that stops answering has crashed, whoever notices it`() {
        assertEquals(State.CRASHED, State.RUNNING.after(ServerInput.BinderDied))
        assertEquals(State.CRASHED, State.RUNNING.after(gone))
    }

    @Test
    fun `a server that was told to stop has not crashed`() =
        listOf(State.STOPPING, State.EXITING, State.PORT_CLOSING).forEach {
            assertEquals("from $it", State.STOPPED, it.after(ServerInput.BinderDied))
            assertEquals("from $it", State.STOPPED, it.after(gone))
        }

    @Test
    fun `a server that is about to exit still answers`() =
        listOf(State.STOPPING, State.EXITING, State.PORT_CLOSING).forEach {
            assertEquals("from $it", it, it.after(alive))
        }

    @Test
    fun `a server that goes on answering did not stop`() =
        assertEquals(State.RUNNING, State.EXITING.after(alive, ageMs = LEAVING_GRACE_MS))

    @Test
    fun `the old server going away does not end a start`() =
        assertEquals(State.STARTING, State.STARTING.after(ServerInput.BinderDied))

    @Test
    fun `a server handed over again while it is stopping does not call the stop off`() =
        assertEquals(State.STOPPING, State.STOPPING.after(ServerInput.BinderArrived))

    @Test
    fun `closing the port says what became of the server`() {
        assertEquals(State.PORT_CLOSING, State.RUNNING.after(ServerInput.PortClosing))
        assertEquals(State.RUNNING, State.PORT_CLOSING.after(ServerInput.PortClosed(isAlive = true)))
        assertEquals(State.STOPPED, State.PORT_CLOSING.after(ServerInput.PortClosed(isAlive = false)))
    }

    @Test
    fun `closing the port with no server running stops nothing`() =
        assertEquals(State.STOPPED, State.STOPPED.after(ServerInput.PortClosing))

    @Test
    fun `only a server that runs can be stopped`() {
        assertEquals(State.STOPPING, State.RUNNING.after(ServerInput.StopAsked(byUser = true)))
        assertEquals(State.CRASHED, State.CRASHED.after(ServerInput.StopAsked(byUser = true)))
        assertEquals(State.EXITING, State.EXITING.after(ServerInput.StopAsked(byUser = true)))
    }

    @Test
    fun `what the user asked for is theirs until it is done, and what follows is not`() {
        val running = ServerMoment(State.RUNNING, sinceMs = 0, byUser = false)
        val stopped =
            running
                .after(ServerInput.StopAsked(byUser = true), nowMs = 1)
                .after(ServerInput.ExitSent, nowMs = 2)
                .after(ServerInput.BinderDied, nowMs = 3)
        assertEquals(ServerMoment(State.STOPPED, sinceMs = 3, byUser = true), stopped)
        assertEquals(false, stopped.after(ServerInput.BinderArrived, nowMs = 4).byUser)
        assertEquals(false, stopped.after(ServerInput.StartBegan(byUser = false), nowMs = 4).byUser)
    }

    @Test
    fun `a crash is nobody's, also of a server that the user started`() {
        val started =
            ServerMoment(State.STOPPED, sinceMs = 0, byUser = false)
                .after(ServerInput.StartBegan(byUser = true), nowMs = 1)
                .after(ServerInput.BinderArrived, nowMs = 2)
        assertEquals(true, started.byUser)
        assertEquals(false, started.after(ServerInput.BinderDied, nowMs = 3).byUser)
    }

    @Test
    fun `asking again does not begin the wait again`() =
        assertEquals(
            ServerMoment(State.STOPPING, sinceMs = 1, byUser = true),
            ServerMoment(State.STOPPING, sinceMs = 1, byUser = true).after(ServerInput.StopAsked(byUser = false), 9),
        )
}
