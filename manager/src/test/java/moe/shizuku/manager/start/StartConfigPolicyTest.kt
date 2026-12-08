package moe.shizuku.manager.start

import moe.shizuku.manager.start.StartConfigPolicy.Config
import moe.shizuku.manager.start.StartConfigPolicy.Rule
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.start.StartConfigPolicy.TransportMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartConfigPolicyTest {

    @Test
    fun `wireless without tcp allows usb after start but forbids wireless after start`() {
        val c = StartConfigPolicy.evaluate(Config(method = TransportMethod.WIRELESS, tcpMode = false))
        assertEquals(Rule.ALLOWED, c.tcpMode)
        assertEquals(Rule.ALLOWED, c.waitForWifi)
        assertEquals(Rule.ALLOWED, c.autoDisableUsbAfterStart)
        assertEquals(Rule.IMPOSSIBLE, c.autoDisableWirelessAfterStart)
    }

    @Test
    fun `wireless with tcp forbids usb after start but allows wireless after start`() {
        val c = StartConfigPolicy.evaluate(Config(method = TransportMethod.WIRELESS, tcpMode = true))
        assertEquals(Rule.IMPOSSIBLE, c.autoDisableUsbAfterStart)
        assertEquals(Rule.ALLOWED, c.autoDisableWirelessAfterStart)
    }

    @Test
    fun `loopback requires tcp mode, forbids waitForWifi and wireless after start, and allows usb after start`() {
        listOf(false, true).forEach { tcp ->
            val c = StartConfigPolicy.evaluate(Config(method = TransportMethod.LOOPBACK, tcpMode = tcp))
            assertEquals(Rule.IMPOSSIBLE, c.waitForWifi)
            assertEquals(Rule.ALLOWED, c.autoDisableUsbAfterStart)
            assertEquals(Rule.IMPOSSIBLE, c.autoDisableWirelessAfterStart)
            assertEquals(Rule.REQUIRED, c.tcpMode)
            assertEquals(Rule.REQUIRED, StartConfigPolicy.tcpModeRule(TransportMethod.LOOPBACK))
            assertTrue(StartConfigPolicy.normalize(Config(TransportMethod.LOOPBACK, tcpMode = tcp)).tcpMode)
        }
    }

    @Test
    fun `required transports match method and tcp mode`() {
        val wirelessNoTcp =
            StartConfigPolicy.requiredActiveTransports(Config(method = TransportMethod.WIRELESS, tcpMode = false))
        assertFalse(wirelessNoTcp.keepUsb)
        assertTrue(wirelessNoTcp.keepWireless)

        val wirelessTcp =
            StartConfigPolicy.requiredActiveTransports(Config(method = TransportMethod.WIRELESS, tcpMode = true))
        assertTrue(wirelessTcp.keepUsb)
        assertTrue(wirelessTcp.keepWireless)

        val usb = StartConfigPolicy.requiredActiveTransports(Config(method = TransportMethod.USB, tcpMode = false))
        assertTrue(usb.keepUsb)
        assertFalse(usb.keepWireless)
    }

    @Test
    fun `a running server came through ADB`() {
        assertEquals(ServerKind.NOT_RUNNING, StartConfigPolicy.serverKind(running = false))
        assertEquals(ServerKind.ADB, StartConfigPolicy.serverKind(running = true))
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
            method = TransportMethod.LOOPBACK,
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
                AdbEnvironment(usbOn, wirelessOn, AdbEnvironment.TcpPort.Set(54321), ServerKind.ADB),
                userUnlocked = unlocked,
            )

        assertEquals(StartConfigPolicy.UsbAfterStart.TURN_OFF, decide())
        assertEquals(StartConfigPolicy.UsbAfterStart.KEEP_ONLY_SWITCH, decide(wirelessOn = false))
        assertEquals(StartConfigPolicy.UsbAfterStart.KEEP_UNTIL_UNLOCK, decide(unlocked = false))
        assertEquals(StartConfigPolicy.UsbAfterStart.LEAVE, decide(usbOn = false))
        assertEquals(
            StartConfigPolicy.UsbAfterStart.LEAVE,
            decide(config = usbOffLoopback.copy(autoDisableUsbAfterStart = false)),
        )
        assertEquals(
            StartConfigPolicy.UsbAfterStart.LEAVE,
            decide(config = usbOffLoopback.copy(method = TransportMethod.USB)),
        )
    }
}
