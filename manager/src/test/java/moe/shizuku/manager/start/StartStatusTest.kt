package moe.shizuku.manager.start

import moe.shizuku.manager.ui.screen.clearSettledStartStatus
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether an instruction is still worth showing.
 *
 * Each of these kinds is one thing to do on the phone - join a network, switch wireless debugging on, open the port -
 * and the question is whether it has since been done. Answering yes when it has is what leaves somebody looking at a
 * step they have already taken.
 */
class StartStatusTest {

    private val connected = true
    private val wirelessOn = DebugSwitchState.ON
    private val port = 5555

    @Test
    fun `a restart goes on beside the server that it replaces, and what it asks for stays on Home`() {
        StartStatusReporter.waitingForWirelessDebugging()
        clearSettledStartStatus(running = true, isStartInFlight = true)
        assertEquals(StartStatus.WaitingForWirelessDebugging, StartStatusReporter.status.value)
        clearSettledStartStatus(running = true, isStartInFlight = false)
        assertEquals(StartStatus.Idle, StartStatusReporter.status.value)
        StartStatusReporter.failed("a failure from before the server came")
        clearSettledStartStatus(running = true, isStartInFlight = true)
        assertEquals(StartStatus.Idle, StartStatusReporter.status.value)
    }

    @Test
    fun `a failure about the network is over once there is a network`() {
        assertTrue(
            StartFailureKind.WIFI.stillInTheWay(wifiConnected = false, wirelessDebugging = wirelessOn, adbPort = port)
        )
        assertFalse(
            StartFailureKind.WIFI.stillInTheWay(
                wifiConnected = connected,
                wirelessDebugging = wirelessOn,
                adbPort = port,
            )
        )
    }

    @Test
    fun `a failure about wireless debugging is over once it is on`() {
        listOf(DebugSwitchState.OFF, DebugSwitchState.UNKNOWN).forEach { notKnownToBeOn ->
            assertTrue(
                "$notKnownToBeOn",
                StartFailureKind.SETTINGS.stillInTheWay(
                    wifiConnected = connected,
                    wirelessDebugging = notKnownToBeOn,
                    adbPort = port,
                ),
            )
        }
        assertFalse(
            StartFailureKind.SETTINGS.stillInTheWay(
                wifiConnected = connected,
                wirelessDebugging = wirelessOn,
                adbPort = port,
            )
        )
    }

    @Test
    fun `a failure about the port is over once there is a port`() {
        assertTrue(
            StartFailureKind.PORT.stillInTheWay(
                wifiConnected = connected,
                wirelessDebugging = wirelessOn,
                adbPort = -1,
            )
        )
        assertTrue(
            StartFailureKind.PORT.stillInTheWay(
                wifiConnected = connected,
                wirelessDebugging = wirelessOn,
                adbPort = 0,
            )
        )
        assertFalse(
            StartFailureKind.PORT.stillInTheWay(
                wifiConnected = connected,
                wirelessDebugging = wirelessOn,
                adbPort = port,
            )
        )
    }

    @Test
    fun `pairing stands until a start answers for it`() {
        // Nothing but a real connection knows whether a phone is paired, and that connection is the
        // start itself: so this one is kept rather than guessed away.
        assertTrue(StartFailureKind.PAIRING.stillInTheWay(connected, wirelessOn, port))
    }

    @Test
    fun `a failure with no particular cause is kept`() {
        assertTrue(StartFailureKind.GENERIC.stillInTheWay(connected, wirelessOn, port))
    }
}
