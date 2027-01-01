package moe.shizuku.manager.start

import moe.shizuku.manager.start.StartConfigPolicy.Config
import moe.shizuku.manager.start.StartConfigPolicy.Rule
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.start.StartConfigPolicy.TransportMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.ServerPower

class StartConfigPolicyTest {

    @Test
    fun `wireless without tcp allows usb after start but forbids wireless after start`() {
        val c = StartConfigPolicy.evaluate(Config(method = WIRELESS, tcpMode = false))
        assertEquals(Rule.ALLOWED, c.tcpMode)
        assertEquals(Rule.ALLOWED, c.waitForWifi)
        assertEquals(Rule.ALLOWED, c.autoDisableUsbAfterStart)
        assertEquals(Rule.IMPOSSIBLE, c.autoDisableWirelessAfterStart)
    }

    @Test
    fun `wireless with tcp forbids usb after start but allows wireless after start`() {
        val c = StartConfigPolicy.evaluate(Config(method = WIRELESS, tcpMode = true))
        assertEquals(Rule.IMPOSSIBLE, c.autoDisableUsbAfterStart)
        assertEquals(Rule.ALLOWED, c.autoDisableWirelessAfterStart)
    }

    @Test
    fun `loopback requires tcp mode, forbids waitForWifi and wireless after start, and allows usb after start`() {
        listOf(false, true).forEach { tcp ->
            val c = StartConfigPolicy.evaluate(Config(method = LOOPBACK, tcpMode = tcp))
            assertEquals(Rule.IMPOSSIBLE, c.waitForWifi)
            assertEquals(Rule.ALLOWED, c.autoDisableUsbAfterStart)
            assertEquals(Rule.IMPOSSIBLE, c.autoDisableWirelessAfterStart)
            assertEquals(Rule.REQUIRED, c.tcpMode)
            assertEquals(Rule.REQUIRED, StartConfigPolicy.tcpModeRule(LOOPBACK))
            assertTrue(StartConfigPolicy.normalize(Config(LOOPBACK, tcpMode = tcp)).tcpMode)
        }
    }

    @Test
    fun `required transports match method and tcp mode`() {
        val wirelessNoTcp = StartConfigPolicy.requiredActiveTransports(Config(method = WIRELESS, tcpMode = false))
        assertFalse(wirelessNoTcp.keepUsb)
        assertTrue(wirelessNoTcp.keepWireless)

        val wirelessTcp = StartConfigPolicy.requiredActiveTransports(Config(method = WIRELESS, tcpMode = true))
        assertTrue(wirelessTcp.keepUsb)
        assertTrue(wirelessTcp.keepWireless)

        val usb = StartConfigPolicy.requiredActiveTransports(Config(method = USB, tcpMode = false))
        assertTrue(usb.keepUsb)
        assertFalse(usb.keepWireless)
    }

    @Test
    fun `only a server that came through ADB dies with adbd`() {
        val kinds =
            listOf(null, ServerPower.ADB, ServerPower.ROOT, ServerPower.ROOT_DROPPED).map(StartConfigPolicy::serverKind)
        assertEquals(ServerKind.entries, kinds)
        assertEquals(listOf(ServerKind.ADB), kinds.filter { it.dependsOnAdbd })
    }

    @Test
    fun `a start with root needs no debugging, no TCP mode and no Wi-Fi, and lets both switches go off after it`() {
        for (tcp in listOf(false, true)) {
            val config = Config(method = TransportMethod.ROOT, tcpMode = tcp)
            assertEquals(
                StartConfigPolicy.Constraints(
                    tcpMode = Rule.NOT_APPLICABLE,
                    waitForWifi = Rule.NOT_APPLICABLE,
                    autoDisableUsbAfterStart = Rule.ALLOWED,
                    autoDisableWirelessAfterStart = Rule.ALLOWED,
                ),
                StartConfigPolicy.evaluate(config),
            )
            assertEquals(
                StartConfigPolicy.RequiredTransports(keepUsb = false, keepWireless = false),
                StartConfigPolicy.requiredActiveTransports(config),
            )
        }
    }

    @Test
    fun `a start turns back on only the switch its method uses`() {
        val turnsBackOn =
            StartConfigPolicy.Restorable.entries.associateWith { thing ->
                TransportMethod.entries.filter { StartConfigPolicy.startTurnsBackOn(thing, it) }.toSet()
            }
        assertEquals(
            mapOf(
                StartConfigPolicy.Restorable.WIRELESS_DEBUGGING to
                    setOf(TransportMethod.WIRELESS, TransportMethod.LOOPBACK),
                StartConfigPolicy.Restorable.USB_DEBUGGING to setOf(TransportMethod.USB),
                StartConfigPolicy.Restorable.TCP_MODE to setOf(TransportMethod.LOOPBACK),
            ),
            turnsBackOn,
        )
    }

    private val usbOffLoopback =
        Config(
            method = LOOPBACK,
            tcpMode = true,
            autoDisableUsb = true,
            autoDisableUsbAfterStart = true,
        )

    @Test
    fun `a start turns USB debugging off only when asked, on, not the only switch, and after the unlock`() {
        fun decide(
            config: Config = usbOffLoopback,
            usbOn: Boolean = true,
            wirelessOn: Boolean = true,
            unlocked: Boolean = true,
        ) =
            StartConfigPolicy.usbAfterStart(
                config,
                AdbEnvironment(usbOn, wirelessOn, AdbEnvironment.TcpPort.Set(54321), ADB),
                userUnlocked = unlocked,
            )

        assertEquals(StartConfigPolicy.UsbAfterStart.TURN_OFF, decide())
        assertEquals(StartConfigPolicy.UsbAfterStart.KEEP_ONLY_SWITCH, decide(wirelessOn = false))
        assertEquals(
            "nobody can tell whether wireless debugging is on",
            StartConfigPolicy.UsbAfterStart.KEEP_ONLY_SWITCH,
            decide(wirelessOn = keepsAdbdUp(null)),
        )
        assertEquals(StartConfigPolicy.UsbAfterStart.KEEP_UNTIL_UNLOCK, decide(unlocked = false))
        assertEquals(StartConfigPolicy.UsbAfterStart.LEAVE, decide(usbOn = false))
        assertEquals(
            StartConfigPolicy.UsbAfterStart.LEAVE,
            decide(config = usbOffLoopback.copy(autoDisableUsbAfterStart = false)),
        )
        assertEquals(
            StartConfigPolicy.UsbAfterStart.LEAVE,
            decide(config = usbOffLoopback.copy(method = USB)),
        )
    }

    @Test
    fun `after a start with root USB debugging may go off as the only switch and before the unlock`() {
        for (server in listOf(ServerKind.ROOT, ServerKind.ROOT_DROPPED)) {
            assertEquals(
                StartConfigPolicy.UsbAfterStart.TURN_OFF,
                StartConfigPolicy.usbAfterStart(
                    usbOffLoopback.copy(method = TransportMethod.ROOT, tcpMode = false),
                    AdbEnvironment(
                        usbDebugging = true,
                        wirelessDebugging = false,
                        tcpPort = AdbEnvironment.TcpPort.Unset,
                        server = server,
                    ),
                    userUnlocked = false,
                ),
            )
        }
    }
}
