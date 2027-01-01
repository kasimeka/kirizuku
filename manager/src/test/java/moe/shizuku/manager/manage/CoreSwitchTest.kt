package moe.shizuku.manager.manage

import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreSwitchTest {
    private fun check(
        expected: Boolean,
        state: State,
        isAnswering: Boolean = false,
        start: StartStatus = StartStatus.Idle,
    ) = assertEquals("$state, $isAnswering, $start", expected, isServiceOn(state, isAnswering, start))

    @Test
    fun `a start under way reads as on from the tap, as on Home`() {
        check(true, State.STOPPED, start = StartStatus.Starting)
        check(true, State.STOPPED, start = StartStatus.WaitingForWirelessDebugging)
        check(true, State.CRASHED, start = StartStatus.Starting)
        check(true, State.STARTING)
    }

    @Test
    fun `a debugging switch that Android shows as on is on, whoever else can be asked`() {
        fun isOn(read: DebugSwitchState, server: Boolean? = null, own: Boolean? = null, isHidden: Boolean = true) =
            platformSwitchIsOn(read, isHidden, { server }, own)
        assertEquals(true, isOn(DebugSwitchState.ON))
        assertEquals(null, isOn(DebugSwitchState.UNKNOWN))
        assertEquals("the server knows best", false, isOn(DebugSwitchState.UNKNOWN, server = false, own = true))
        assertEquals(true, isOn(DebugSwitchState.UNKNOWN, own = true))
        assertEquals(false, isOn(DebugSwitchState.OFF, isHidden = false))
    }

    @Test
    fun `a start that ended leaves what the server says`() {
        check(false, State.STOPPED, start = StartStatus.Failed("no port"))
        check(true, State.RUNNING, isAnswering = true, start = StartStatus.Succeeded)
        check(true, State.STOPPED, isAnswering = true)
    }

    @Test
    fun `a server on its way out reads as off while it still answers`() {
        listOf(State.CALLED_OFF, State.STOPPING, State.EXITING).forEach { check(false, it, isAnswering = true) }
    }
}
