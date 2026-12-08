package moe.shizuku.manager.start

import moe.shizuku.manager.start.AdbEnvironment.Event
import moe.shizuku.manager.start.AdbEnvironment.Loss
import moe.shizuku.manager.start.AdbEnvironment.TcpPort
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbEnvironmentTest {

    private fun env(
        usb: Boolean = false,
        wireless: Boolean = true,
        port: TcpPort = TcpPort.Set(54321),
        server: ServerKind = ServerKind.ADB,
    ) = AdbEnvironment(usb, wireless, port, server)

    @Test
    fun `adbd runs on either switch`() {
        assertTrue(env(usb = false, wireless = true).adbdRuns)
        assertFalse(env(usb = false, wireless = false).adbdRuns)
    }

    @Test
    fun `the TCP port listens while adbd runs, with usb debugging off too`() {
        assertEquals(TcpPort.Set(54321), env(usb = false).tcpPortListening)
        assertNull(env(usb = false, wireless = false).tcpPortListening)
        assertNull(env(port = TcpPort.Unset).tcpPortListening)
    }

    @Test
    fun `turning off the switch that keeps adbd up stops shizuku and closes the port`() {
        assertEquals(
            listOf(Loss.ShizukuStops, Loss.TcpPortCloses(54321)),
            env(usb = false).lossesFrom(Event.WirelessDebugging(on = false)),
        )
        assertTrue(env(usb = true).lossesFrom(Event.WirelessDebugging(on = false)).isEmpty())
        assertTrue(env(usb = true).lossesFrom(Event.UsbDebugging(on = false)).isEmpty())
        assertEquals(
            listOf(Loss.ShizukuStops, Loss.TcpPortCloses(54321)),
            env(usb = true, wireless = false).lossesFrom(Event.UsbDebugging(on = false)),
        )
    }

    @Test
    fun `turning off developer options takes nothing away`() {
        assertTrue(env(usb = false).lossesFrom(Event.DeveloperOptions(on = false)).isEmpty())
        assertTrue(env(usb = true).lossesFrom(Event.DeveloperOptions(on = false)).isEmpty())
        assertEquals(env(), env().after(Event.DeveloperOptions(on = false)))
    }

    @Test
    fun `closing the TCP port restarts adbd, which stops shizuku but is not itself a loss`() {
        assertEquals(listOf(Loss.ShizukuStops), env(usb = true).lossesFrom(Event.TcpPortClosed))
        assertEquals(listOf(Loss.ShizukuStops), env(usb = false).lossesFrom(Event.TcpPortClosed))
        assertTrue(env(server = ServerKind.NOT_RUNNING).lossesFrom(Event.TcpPortClosed).isEmpty())
        assertTrue(env(usb = true).after(Event.TcpPortClosed).adbdRuns)
    }

    @Test
    fun `a property reading 0 or -1 is no port`() {
        assertEquals(TcpPort.Unset, TcpPort.of(0))
        assertEquals(TcpPort.Unset, TcpPort.of(-1))
        assertEquals(TcpPort.Set(5555), TcpPort.of(5555))
    }
}
