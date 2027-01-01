package moe.shizuku.manager.stop

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import moe.shizuku.manager.authorization.UnknownToServerException
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.utils.ServerInput
import moe.shizuku.manager.utils.ServerMoment
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A stop from its first step to its last over a phone made of values, whose server goes through the same states as the
 * real one. [meanwhile] is what happens on the phone while hiding is put back, which takes seconds.
 */
class StopStepsTest {
    private val vpn = setOf(Signal.VPN)

    private inner class Phone(
        state: State,
        var mark: StopMark = StopMark.NONE,
        val unrestored: Set<Signal> = emptySet(),
        val betweenLooks: Phone.() -> Unit = {},
        val asPartsEnd: Phone.() -> Unit = {},
        val meanwhile: Phone.() -> Unit = {},
    ) : StopSteps {
        private var moment = ServerMoment(state, sinceMs = 0, byUser = false)
        val done = mutableListOf<String>()
        var pauses = 0
        var settledWith: StopMark? = null
        val comeback = Comeback(endStop = { changeMark { StopMark.NONE } != StopMark.NONE })
        val state
            get() = moment.state

        fun tell(input: ServerInput) {
            val old = moment.state
            moment = moment.after(input, nowMs = 1)
            if (moment.state == State.RUNNING && old != State.RUNNING) comeback.onServerRuns()
        }

        override fun changeMark(next: (StopMark) -> StopMark): StopMark = mark.also { mark = next(it) }

        override fun isServerUnheardOf(): Boolean = state == State.STOPPED

        override fun pauseBetweenLooks() {
            pauses++
            betweenLooks()
        }

        override fun putHidingBack(): Set<Signal> {
            done += "hiding"
            meanwhile()
            return unrestored
        }

        override fun isServerThere(): Boolean = state in setOf(State.RUNNING, State.STOPPING, State.EXITING)

        override fun callOffStarts() {
            done += "starts"
        }

        override fun settle() {
            done += "parts"
            settledWith = mark
            if (done.count { it == "parts" } == 1) asPartsEnd()
        }

        override fun turnOffWhatAStartLeft() {
            done += "switches"
        }

        override fun takeServerChangesBack() {
            done += "root"
        }

        override fun askServerToGo() {
            done += "server"
            tell(ServerInput.StopAsked(byUser = true))
        }

        override fun endApp() {
            done += "kirizuku"
        }
    }

    private fun Phone.stop(mark: StopMark) = stop(mark, comeback, this)

    @Test
    fun `a stop ends the starts and the parts before the server, and harakiri ends kirizuku last`() {
        val phone = Phone(State.RUNNING)
        assertEquals(StopOutcome.Stopping, phone.stop(StopMark.STOP))
        assertEquals(listOf("hiding", "starts", "parts", "switches", "root", "server"), phone.done)
        assertEquals(State.STOPPING to StopMark.STOP, phone.state to phone.mark)

        val ended = Phone(State.STOPPED)
        assertEquals(StopOutcome.Stopping, ended.stop(StopMark.HARAKIRI))
        assertEquals(listOf("hiding", "starts", "parts", "switches", "root", "server", "kirizuku"), ended.done)
    }

    @Test
    fun `a server that arrives during the stop goes too, and the stop holds`() {
        listOf(StopMark.STOP, StopMark.HARAKIRI).forEach { mark ->
            val phone = Phone(State.STARTING) { tell(ServerInput.BinderArrived) }
            assertEquals(StopOutcome.Stopping, phone.stop(mark))
            assertEquals(State.STOPPING to mark, phone.state to phone.mark)
            assertEquals(mark, phone.settledWith)
        }
    }

    @Test
    fun `a stop waits for the server of a process that has just started, but not for ever`() {
        val phone = Phone(State.STOPPED, betweenLooks = { tell(ServerInput.BinderArrived) })
        assertEquals(StopOutcome.Stopping, phone.stop(StopMark.STOP))
        assertEquals(Triple(State.STOPPING, StopMark.STOP, 1), Triple(phone.state, phone.mark, phone.pauses))

        val without = Phone(State.STOPPED)
        assertEquals(StopOutcome.Stopping, without.stop(StopMark.STOP))
        assertEquals(Triple(State.STOPPED, StopMark.STOP, 2), Triple(without.state, without.mark, without.pauses))
    }

    @Test
    fun `a start by itself during the stop is called off, and its server sent away`() {
        val phone = Phone(State.STOPPED) { tell(ServerInput.StartBegan(byUser = false)) }
        assertEquals(StopOutcome.Stopping, phone.stop(StopMark.HARAKIRI))
        phone.tell(ServerInput.BinderArrived)
        assertEquals(State.STOPPING to StopMark.HARAKIRI, phone.state to phone.mark)
    }

    @Test
    fun `a server that comes long after a stop ends it`() {
        val phone = Phone(State.STOPPED)
        assertEquals(StopOutcome.Stopping, phone.stop(StopMark.STOP))
        phone.tell(ServerInput.BinderArrived)
        assertEquals(State.RUNNING to StopMark.NONE, phone.state to phone.mark)
    }

    @Test
    fun `a start of the user during the stop ends it`() {
        val phone = Phone(State.RUNNING) { comeback.onStartWanted() }
        assertEquals(StopOutcome.Overtaken, phone.stop(StopMark.HARAKIRI))
        assertEquals(State.RUNNING to StopMark.NONE, phone.state to phone.mark)
        assertEquals(listOf("hiding", "parts"), phone.done)

        val stuck = Phone(State.RUNNING, unrestored = vpn) { comeback.onStartWanted() }
        assertEquals("also where hiding is stuck", StopOutcome.Overtaken, stuck.stop(StopMark.STOP))
    }

    @Test
    fun `a start of the user while the parts end keeps its server`() {
        val phone = Phone(State.RUNNING, asPartsEnd = { comeback.onStartWanted() })
        assertEquals(StopOutcome.Overtaken, phone.stop(StopMark.STOP))
        assertEquals(State.RUNNING to StopMark.NONE, phone.state to phone.mark)
        assertEquals("the parts are back", StopMark.NONE, phone.settledWith)
    }

    @Test(timeout = 10_000)
    fun `two stops that hiding prevents leave no mark`() {
        val isFirstOver = CountDownLatch(1)
        val isSecondUnderWay = CountDownLatch(1)
        lateinit var second: Thread
        val restores =
            ArrayDeque<Phone.() -> Unit>(
                listOf(
                    {
                        second = thread {
                            val _ = stop(StopMark.HARAKIRI)
                        }
                        while (second.state != Thread.State.BLOCKED && isSecondUnderWay.count > 0) Thread.sleep(1)
                    },
                    {
                        isSecondUnderWay.countDown()
                        isFirstOver.await()
                    },
                )
            )
        val phone = Phone(State.RUNNING, unrestored = vpn) { restores.removeFirst()() }

        assertEquals(StopOutcome.HidingStuck(vpn), phone.stop(StopMark.STOP))
        isFirstOver.countDown()
        second.join()
        assertEquals(StopMark.NONE to StopMark.NONE, phone.mark to phone.settledWith)
    }

    @Test
    fun `a stop that no longer holds turns no switch off`() {
        val both = SwitchesOff(usbDebugging = true, wirelessDebugging = true)
        val none = SwitchesOff(usbDebugging = false, wirelessDebugging = false)
        assertEquals(listOf(none, both, both, both), StopMark.entries.sorted().map(both::whileStopped))
    }

    @Test
    fun `where hiding is stuck nothing is stopped`() {
        val phone = Phone(State.RUNNING, unrestored = vpn)
        assertEquals(StopOutcome.HidingStuck(vpn), phone.stop(StopMark.STOP))
        assertEquals(State.RUNNING to StopMark.NONE, phone.state to phone.mark)
        assertEquals(StopMark.NONE, phone.settledWith)
    }

    @Test
    fun `a server that arrives during a stop that hiding prevents brings the parts back`() {
        val phone = Phone(State.STOPPED, mark = StopMark.STOP, unrestored = vpn) { tell(ServerInput.BinderArrived) }
        assertEquals(StopOutcome.HidingStuck(vpn), phone.stop(StopMark.STOP))
        assertEquals(StopMark.NONE, phone.settledWith)
    }

    @Test
    fun `without a server what hiding left does not prevent a stop`() {
        val phone = Phone(State.STOPPED, unrestored = vpn)
        assertEquals(StopOutcome.Stopping, phone.stop(StopMark.STOP))
        assertEquals(StopMark.STOP, phone.mark)
    }

    private val last = LastWishes(endsManager = false, SwitchesOff(usbDebugging = true, wirelessDebugging = false))

    @Test
    fun `a server turns the switches off itself as it goes`() {
        val calls = mutableListOf<Any>()
        sendServerAway(last, exit = { calls += "exit" }) { calls += it }
        assertEquals(listOf<Any>(last), calls)
    }

    @Test
    fun `a server from before an update is sent away too`() {
        val calls = mutableListOf<Any>()
        sendServerAway(last, exit = { calls += "exit" }) {
            calls += it
            throw UnknownToServerException(0)
        }
        assertEquals(listOf(last, "exit"), calls)
    }
}
