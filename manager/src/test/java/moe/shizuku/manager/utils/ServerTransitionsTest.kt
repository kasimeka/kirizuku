package moe.shizuku.manager.utils

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.stop.StopMark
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
    fun `a start waits for the server that was told to go`() = runBlocking {
        suspend fun goesOnAt(vararg states: State): State {
            var seen = State.STARTING
            flowOf(*states).onEach { seen = it }.awaitLeft()
            return seen
        }
        for (leaving in listOf(State.EXITING, State.SENT_AWAY, State.PORT_CLOSING)) {
            assertEquals("from $leaving", State.STOPPED, goesOnAt(leaving, State.STOPPED))
        }
        assertEquals("nothing leaves", State.CRASHED, goesOnAt(State.CRASHED, State.RUNNING))
    }

    @Test
    fun `a server that was told to stop has not crashed`() =
        listOf(State.STOPPING, State.EXITING, State.PORT_CLOSING).forEach {
            assertEquals("from $it", State.STOPPED, it.after(ServerInput.BinderDied))
            assertEquals("from $it", State.STOPPED, it.after(gone))
        }

    @Test
    fun `a server that another user sent away has not crashed`() =
        assertEquals(
            listOf(State.SENT_AWAY, State.STOPPED),
            listOf(ServerInput.StoppedElsewhere, ServerInput.BinderDied)
                .runningFold(State.RUNNING) { state, input ->
                    state.after(input)
                }
                .drop(1),
        )

    @Test
    fun `a restart that another user's stop called off brings no server back`() {
        val calledOff = State.STARTING.after(ServerInput.StoppedElsewhere)
        assertEquals(State.STOPPING, calledOff.after(ServerInput.BinderArrived))
    }

    /** The server ends kirizuku with Harakiri, which then cannot say any more that Shizuku stopped. */
    @Test
    fun `automation apps hear of a stop once, and with harakiri before kirizuku ends`() {
        fun told(mark: StopMark) =
            listOf(State.RUNNING, State.STOPPING, State.EXITING, State.STOPPED).zipWithNext { from, to ->
                to.announced(from, mark)
            }
        assertEquals(listOf(null, null, AnnouncedStatus.STOPPED), told(StopMark.STOP))
        assertEquals(listOf(null, AnnouncedStatus.STOPPED, null), told(StopMark.HARAKIRI))
        assertEquals(AnnouncedStatus.RUNNING, State.RUNNING.announced(State.STARTING, StopMark.NONE))
        assertEquals(AnnouncedStatus.STOPPED, State.CRASHED.announced(State.RUNNING, StopMark.NONE))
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
    fun `the debugging switches go off after a stop here, also one that no server came before`() {
        val turnOff = State.entries.filter { stopsHere(it, State.STOPPED) }
        assertEquals(
            listOf(State.CALLED_OFF, State.STOPPING, State.EXITING, State.PORT_CLOSING).toSet(),
            turnOff.toSet(),
        )
        assertEquals(emptyList<State>(), State.entries.filter { it != State.STOPPED && stopsHere(State.STOPPING, it) })
    }

    @Test
    fun `a server that comes of a start called off is sent away`() {
        val calledOff = State.STARTING.after(ServerInput.StopAsked(byUser = true))
        assertEquals(State.CALLED_OFF, calledOff)
        assertEquals(State.STOPPING, calledOff.after(ServerInput.BinderArrived))
        assertEquals(State.STOPPING, calledOff.after(alive))
        assertEquals(State.STOPPING, calledOff.after(ServerInput.StartFailed(isAlive = true)))
    }

    @Test
    fun `a server that comes of a start called off is sent away, also after the one it was to replace`() {
        val restarting = ServerMoment(State.STARTING, sinceMs = 0, byUser = true)
        val leaving = restarting.after(ServerInput.StopAsked(byUser = true), nowMs = 1).after(alive, nowMs = 2)
        val stopped = leaving.after(ServerInput.BinderDied, nowMs = 3)
        assertEquals(State.STOPPED, stopped.state)

        assertEquals(State.STOPPING, stopped.after(ServerInput.BinderArrived, nowMs = 4).state)
        assertEquals(State.STOPPING, stopped.after(alive, nowMs = 4).state)
        val exiting = leaving.after(ServerInput.ExitSent, nowMs = 3)
        assertEquals(State.STOPPING, exiting.after(ServerInput.BinderArrived, nowMs = 4).state)

        val later = 1 + STARTING_GRACE_MS
        assertEquals(State.RUNNING, stopped.after(ServerInput.BinderArrived, nowMs = later).state)
        val again = stopped.after(ServerInput.StartBegan(byUser = true), nowMs = 4)
        assertEquals(State.RUNNING, again.after(ServerInput.BinderArrived, nowMs = 5).state)
    }

    @Test
    fun `a start called off that nothing came of is over, at the latest when a start would be`() {
        assertEquals(State.STOPPED, State.CALLED_OFF.after(ServerInput.StartFailed(isAlive = false)))
        assertEquals(State.CALLED_OFF, State.CALLED_OFF.after(gone))
        assertEquals(State.STOPPED, State.CALLED_OFF.after(gone, ageMs = STARTING_GRACE_MS))
    }

    @Test
    fun `a start can follow one that was called off`() =
        assertEquals(State.STARTING, State.CALLED_OFF.after(ServerInput.StartBegan(byUser = true)))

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
    fun `widgets that cannot be drawn keep nobody from hearing`() {
        val failures = mutableListOf<String?>()
        val heard = mutableListOf<State>()
        listOf(State.RUNNING, State.CRASHED).forEach { state ->
            tellEveryone(
                state,
                redraw = { error("the user is locked") },
                listeners = listOf({ error("a listener") }, { heard += it }),
                onFailure = { failures += it.message },
            )
        }
        assertEquals(listOf(State.RUNNING, State.CRASHED), heard)
        assertEquals(listOf("the user is locked", "a listener", "the user is locked", "a listener"), failures)
    }

    @Test
    fun `asking again does not begin the wait again`() =
        assertEquals(
            ServerMoment(State.STOPPING, sinceMs = 1, byUser = true),
            ServerMoment(State.STOPPING, sinceMs = 1, byUser = true).after(ServerInput.StopAsked(byUser = false), 9),
        )
}
