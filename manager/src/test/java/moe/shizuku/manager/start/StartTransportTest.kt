package moe.shizuku.manager.start

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ShizukuSettings.StartMethod
import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import moe.shizuku.manager.utils.awaitServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether a start has to wait for a network, which is the difference between a start that happens on a device with no
 * Wi-Fi and one that sits there until a network appears.
 */
class StartTransportTest {

    @Test
    fun `a TCP port with TCP mode on needs no network`() {
        assertFalse(StartTransport.wifiRequired(tcpPort = 5555, tcpMode = true))
    }

    @Test
    fun `TCP mode off closes the port, so the network is needed again`() {
        assertTrue(StartTransport.wifiRequired(tcpPort = 5555, tcpMode = false))
    }

    @Test
    fun `no port means discovery, which means the network`() {
        assertTrue(StartTransport.wifiRequired(tcpPort = -1, tcpMode = true))
        assertTrue(StartTransport.wifiRequired(tcpPort = 0, tcpMode = true))
    }

    @Test
    fun `the TCP port is a fallback whenever there is one`() {
        assertEquals(port(5555), StartTransport.tcpPortFallback(5555))
    }

    @Test
    fun `there is nothing to fall back to without a port`() {
        assertNull(StartTransport.tcpPortFallback(-1))
        assertNull(StartTransport.tcpPortFallback(0))
    }

    @Test
    fun `a dead TCP port does not hide what the user has to do`() {
        val after = StartTransport.UserTurn.entries.associateWith { StartTransport.portAfterSearch(it, port(5555)) }
        assertEquals(
            mapOf(
                StartTransport.UserTurn.NONE to port(5555),
                StartTransport.UserTurn.CONNECT_WIFI to null,
                StartTransport.UserTurn.TURN_ON_SWITCH to null,
            ),
            after,
        )
    }

    @Test
    fun `loopback does not wait for a network either`() {
        // Waiting would gate the start the setting exists to make possible.
        assertFalse(StartTransport.wifiRequired(tcpPort = -1, tcpMode = false, overLoopback = true))
        assertFalse(StartTransport.wifiRequired(tcpPort = 5555, tcpMode = false, overLoopback = true))
    }

    // -- which port a start uses ----------------------------------------------------------------

    @Test
    fun `a start with TCP mode on and a live port uses that port`() {
        // The transport the promise above is about: the port TCP mode keeps open is the one the
        // start should take, rather than looking for a wireless one over the network it said it
        // did not need.
        assertTrue(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = 5555,
                tcpMode = true,
                portListening = true,
            )
        )
    }

    @Test
    fun `TCP mode without a port leaves the wireless search alone`() {
        // A mode is not the port itself: with nothing listening there is nothing to use, and
        // discovery is the only way to a port at all.
        assertFalse(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = -1,
                tcpMode = true,
                portListening = false,
            )
        )
        assertFalse(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = 0,
                tcpMode = true,
                portListening = false,
            )
        )
    }

    @Test
    fun `a port that is only a number in the setting is not taken`() {
        // Issue #71. `service.adb.tcp.port` outlives adbd, so a phone whose debugging toggles were
        // turned off when Shizuku stopped still reads the port the daemon was using. Taken, the
        // start connects to nothing and never reaches the search that writes wireless debugging
        // back on; left to discovery, the search brings the daemon and the toggle back with it.
        assertFalse(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = 5555,
                tcpMode = true,
                portListening = false,
            )
        )
    }

    @Test
    fun `a port left open with TCP mode off is not taken by a wireless start`() {
        // Unchanged from before: the mode is what says a port is wanted, and one left behind is not
        // an invitation to skip discovery.
        assertFalse(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = 5555,
                tcpMode = false,
                portListening = true,
            )
        )
    }

    @Test
    fun `the USB method and platforms without TLS use the TCP port as before`() {
        assertTrue(
            StartTransport.tcpPortInUse(
                usbMethod = true,
                tlsSupported = true,
                tcpPort = -1,
                tcpMode = false,
                portListening = false,
            )
        )
        assertTrue(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = false,
                tcpPort = -1,
                tcpMode = false,
                portListening = false,
            )
        )
    }

    @Test
    fun `a USB start borrows wireless debugging where nothing brings its port back`() {
        val port = Port.of(5555)
        assertTrue(StartTransport.opensPortOverWireless(port, isListening = false, tookUsbSwitch = false))
        assertTrue(StartTransport.opensPortOverWireless(null, isListening = false, tookUsbSwitch = true))
        assertFalse(StartTransport.opensPortOverWireless(port, isListening = true, tookUsbSwitch = false))
        assertFalse(StartTransport.opensPortOverWireless(port, isListening = false, tookUsbSwitch = true))
    }

    @Test
    fun `the USB method keeps its port with the daemon down`() {
        // A USB start is the port or nothing: it never hands over to wireless, so a dead one is the
        // failure it reports rather than a reason to look for another transport.
        assertTrue(
            StartTransport.tcpPortInUse(
                usbMethod = true,
                tlsSupported = true,
                tcpPort = 5555,
                tcpMode = false,
                portListening = false,
            )
        )
    }

    @Test
    fun `the two answers agree when a port is what removes the need for a network`() {
        val tcpPort = 5555
        val tcpMode = true

        assertFalse(StartTransport.wifiRequired(tcpPort, tcpMode))
        assertTrue(
            StartTransport.tcpPortInUse(
                usbMethod = false,
                tlsSupported = true,
                tcpPort = tcpPort,
                tcpMode = tcpMode,
                portListening = true,
            )
        )
    }

    @Test
    fun `every start over ADB waits for the user where Android refuses the switch`() {
        listOf(StartMethod.USB, StartMethod.WIRELESS, StartMethod.LOOPBACK).forEach { method ->
            val search = StartTransport.wirelessSearch(method, TURN_ON_SWITCH, beforeUnlock = false)
            assertTrue("$method asks", search.asksUser)
            assertTrue("$method leaves time for it", search.limitMs >= 60_000)

            assertFalse("$method", StartTransport.wirelessSearch(method, TURN_ON_SWITCH, beforeUnlock = true).asksUser)
            assertFalse("$method", StartTransport.wirelessSearch(method, NONE, beforeUnlock = false).asksUser)
        }
    }

    @Test
    fun `without a network the user hears of it soon, whatever the method`() {
        listOf(StartMethod.USB, StartMethod.WIRELESS, StartMethod.LOOPBACK).forEach { method ->
            val search = StartTransport.wirelessSearch(method, CONNECT_WIFI, beforeUnlock = false)
            assertTrue("$method", search.limitMs <= 10_000)
        }
    }

    private fun checkTurn(
        expected: StartTransport.UserTurn,
        written: SettingWrite = REFUSED,
        switch: DebugSwitchState = UNKNOWN,
        hasNetwork: Boolean = true,
    ) = assertEquals(expected, StartTransport.userTurn(written, switch, hasNetwork))

    @Test
    fun `the user is asked for the switch only where Android refused it and it is not known to be on`() {
        checkTurn(StartTransport.UserTurn.TURN_ON_SWITCH)
        checkTurn(StartTransport.UserTurn.TURN_ON_SWITCH, switch = OFF)
        checkTurn(StartTransport.UserTurn.NONE, written = UNCHECKED)
        checkTurn(StartTransport.UserTurn.NONE, switch = ON)
    }

    @Test
    fun `without a network the user is asked for Wi-Fi, as the switch does not stay on`() {
        checkTurn(StartTransport.UserTurn.CONNECT_WIFI, hasNetwork = false)
        checkTurn(StartTransport.UserTurn.NONE, written = UNCHECKED, hasNetwork = false)
        checkTurn(StartTransport.UserTurn.NONE, switch = ON, hasNetwork = false)
    }

    @Test
    fun `the user is not asked any more once the start goes on`() {
        val said = mutableListOf<String>()
        val isAsking = CompletableDeferred<Unit>()
        val port = runBlocking {
            searchWhileAsking(
                ask = {
                    try {
                        isAsking.complete(Unit)
                        awaitCancellation()
                    } finally {
                        said += "waiting"
                    }
                },
                untilServerComes = { awaitCancellation() },
                search = {
                    isAsking.await()
                    40001
                },
                onFound = { said += "starting" },
            )
        }
        assertEquals(40001, port)
        assertEquals(listOf("waiting", "starting"), said)
    }

    @Test
    fun `a server that comes while the user is asked ends the start`() {
        val asked = CompletableDeferred<Unit>()
        var isSearching = true
        var isFound = false
        val came = runBlocking {
            withTimeout(5_000) {
                runCatching {
                    searchWhileAsking<Int>(
                        ask = {
                            asked.complete(Unit)
                            awaitCancellation()
                        },
                        untilServerComes = { asked.await() },
                        search = {
                            try {
                                awaitCancellation()
                            } finally {
                                isSearching = false
                            }
                        },
                        onFound = { isFound = true },
                    )
                }
            }
        }
        assertTrue("$came", came.exceptionOrNull() is ServerCameException)
        assertFalse("the search goes on", isSearching)
        assertFalse("the start goes on", isFound)
    }

    @Test
    fun `a server to be replaced does not count as one that came`() {
        assertTrue(isServerAwaited(ranBefore = false, State.STOPPED, State.RUNNING))
        assertTrue(isServerAwaited(ranBefore = false, State.RUNNING))
        assertFalse(isServerAwaited(ranBefore = false, State.STOPPED, State.STARTING))
        assertFalse(isServerAwaited(ranBefore = true, State.RUNNING))
        assertTrue(isServerAwaited(ranBefore = true, State.RUNNING, State.CRASHED, State.RUNNING))
    }

    /** Whether one came by the end of [states]. */
    private fun isServerAwaited(ranBefore: Boolean, vararg states: State): Boolean = runBlocking {
        runCatching { states.asFlow().awaitServer(ranBefore) }.isSuccess
    }

    @Test
    fun `candidates keep the order and say where each came from, and what kind of port it is`() {
        assertEquals(
            listOf(
                StartTransport.PortCandidate(classic(5555), TCP_PORT_PROPERTY),
                StartTransport.PortCandidate(wireless(40001), TLS_PROPERTY),
                StartTransport.PortCandidate(wireless(43279), REMEMBERED),
                StartTransport.PortCandidate(classic(5556), APP_SETTING),
            ),
            StartTransport.candidatePorts(
                configured = 5555,
                tlsProperty = 40001,
                remembered = wireless(43279),
                appTcpPort = 5556,
            ),
        )
    }

    @Test
    fun `a port two guesses agree on is asked once, under the first`() {
        assertEquals(
            listOf(StartTransport.PortCandidate(classic(5555), TCP_PORT_PROPERTY)),
            StartTransport.candidatePorts(
                configured = 5555,
                tlsProperty = -1,
                remembered = classic(5555),
                appTcpPort = 5555,
            ),
        )
    }

    @Test
    fun `numbers outside the port range are no candidates`() {
        assertTrue(
            StartTransport.candidatePorts(configured = 65_536, tlsProperty = 70_000, remembered = null, appTcpPort = 0)
                .isEmpty()
        )
    }

    @Test
    fun `candidates without a port are dropped`() {
        assertTrue(
            StartTransport.candidatePorts(
                    configured = -1,
                    tlsProperty = 0,
                    remembered = null,
                    appTcpPort = 0,
                )
                .isEmpty()
        )
    }

    @Test
    fun `a wireless port from an earlier boot is not remembered`() {
        assertEquals(
            StartTransport.RememberedPort.OtherBoot,
            StartTransport.rememberedPortVerdict(
                lastPort = 36371,
                lastWasClassic = false,
                lastBoot = 41,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
    }

    @Test
    fun `a wireless port from this boot is remembered as wireless debugging`() {
        assertEquals(
            StartTransport.RememberedPort.Usable(wireless(36371)),
            StartTransport.rememberedPortVerdict(
                lastPort = 36371,
                lastWasClassic = false,
                lastBoot = 42,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
    }

    @Test
    fun `a wireless port with no boot recorded is not trusted`() {
        assertEquals(
            StartTransport.RememberedPort.UnknownBoot,
            StartTransport.rememberedPortVerdict(
                lastPort = 36371,
                lastWasClassic = false,
                lastBoot = -1,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
        assertEquals(
            StartTransport.RememberedPort.UnknownBoot,
            StartTransport.rememberedPortVerdict(
                lastPort = 36371,
                lastWasClassic = false,
                lastBoot = 42,
                currentBoot = -1,
                appTcpPort = 5555,
            ),
        )
    }

    @Test
    fun `the TCP port survives a restart, as the classic TCP port`() {
        assertEquals(
            StartTransport.RememberedPort.Usable(classic(5556)),
            StartTransport.rememberedPortVerdict(
                lastPort = 5556,
                lastWasClassic = true,
                lastBoot = 41,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
        // Saved by a version that did not record the transport's boot, but it is the app's own port.
        assertEquals(
            StartTransport.RememberedPort.Usable(classic(5555)),
            StartTransport.rememberedPortVerdict(
                lastPort = 5555,
                lastWasClassic = false,
                lastBoot = -1,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
    }

    @Test
    fun `a USB start needs Wi-Fi only to open a port that is not there, and a TV has its wire`() {
        fun needsWifi(tcpPort: Port? = null, isWifiConnected: Boolean = false, isTelevision: Boolean = false) =
            StartTransport.usbStartNeedsWifi(tcpPort, isWifiConnected, isTelevision)
        assertEquals(true, needsWifi())
        assertEquals(false, needsWifi(tcpPort = port(5555)))
        assertEquals(false, needsWifi(isTelevision = true))
        assertEquals(false, needsWifi(isWifiConnected = true))
    }

    @Test
    fun `the question before a stop knows which start will need Wi-Fi`() {
        fun needing(tcpPort: Int, tcpMode: Boolean, isTelevision: Boolean = false) =
            StartMethod.entries.filter { StartTransport.nextStartNeedsWifi(it, tcpPort, tcpMode, isTelevision) }.toSet()
        val wireless = StartMethod.WIRELESS
        assertEquals(setOf(wireless, StartMethod.USB), needing(tcpPort = -1, tcpMode = true))
        assertEquals(setOf(wireless), needing(tcpPort = 5555, tcpMode = false))
        assertEquals(emptySet<Any>(), needing(tcpPort = 5555, tcpMode = true))
        assertEquals(emptySet<Any>(), needing(tcpPort = -1, tcpMode = false, isTelevision = true))
    }

    @Test
    fun `a start over the TCP port turns wireless debugging off only where USB debugging keeps adbd up`() {
        fun isNeeded(isUsbOn: Boolean?, viaTcp: Boolean = true, overLoopback: Boolean = false) =
            StartTransport.needsWirelessOn(viaTcp, overLoopback) { isUsbOn }
        assertEquals(listOf(false, true, true), listOf(true, false, null).map { isNeeded(it) })
        assertEquals(true, isNeeded(isUsbOn = true, viaTcp = false))
        assertEquals(true, isNeeded(isUsbOn = true, overLoopback = true))
    }

    @Test
    fun `nothing recorded is nothing remembered`() {
        assertEquals(
            StartTransport.RememberedPort.None,
            StartTransport.rememberedPortVerdict(
                lastPort = -1,
                lastWasClassic = false,
                lastBoot = -1,
                currentBoot = 42,
                appTcpPort = 5555,
            ),
        )
    }

    private fun port(value: Int) = checkNotNull(Port.of(value))

    private fun classic(value: Int) = AdbEndpoint.ClassicTcp(port(value))

    private fun wireless(value: Int) = AdbEndpoint.WirelessDebugging(port(value))
}
