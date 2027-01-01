package moe.shizuku.manager.adb

import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessPageStepTest {
    private fun check(
        switch: DebugSwitchState,
        expected: WirelessPageStep,
        isPageShown: Boolean = true,
        hasOffSwitch: Boolean = true,
    ) = assertEquals(expected, wirelessPageStep(switch, isPageShown, hasOffSwitch))

    @Test
    fun `where Android hides the switch, the one on the page decides`() {
        check(DebugSwitchState.UNKNOWN, WirelessPageStep.TURN_ON)
        check(DebugSwitchState.UNKNOWN, WirelessPageStep.SCROLL, hasOffSwitch = false)
    }

    @Test
    fun `no switch of the page before is turned on by mistake`() {
        check(DebugSwitchState.UNKNOWN, WirelessPageStep.SCROLL, isPageShown = false)
    }

    @Test
    fun `a switch that Android shows is believed`() {
        check(DebugSwitchState.OFF, WirelessPageStep.TURN_ON, isPageShown = false)
        check(DebugSwitchState.OFF, WirelessPageStep.WAIT, hasOffSwitch = false)
        check(DebugSwitchState.ON, WirelessPageStep.SCROLL)
    }
}
