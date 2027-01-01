package moe.shizuku.manager.start

import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.manage.hidingStopsShizuku
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingWriteTest {
    private val asked = mutableListOf<String>()

    private fun way(name: String, answer: SettingWrite): () -> SettingWrite = {
        asked += name
        answer
    }

    @Test
    fun `nobody else is asked once a way worked`() {
        assertEquals(
            SettingWrite.UNCHECKED,
            writeInTurn(way("app", UNCHECKED), way("server", WRITTEN), way("root", WRITTEN)),
        )
        assertEquals(listOf("app"), asked)
    }

    @Test
    fun `what Android refuses the app goes through the server and then root`() {
        assertEquals(
            SettingWrite.WRITTEN,
            writeInTurn(way("app", REFUSED), way("server", REFUSED), way("root", WRITTEN)),
        )
        assertEquals(listOf("app", "server", "root"), asked)
    }

    @Test
    fun `root is next when no server runs`() =
        assertEquals(SettingWrite.UNCHECKED, writeInTurn(way("app", REFUSED), server = null, way("root", UNCHECKED)))

    @Test
    fun `root is not asked about what Android changes back`() {
        assertEquals(
            SettingWrite.NOT_KEPT,
            writeInTurn(way("app", NOT_KEPT), way("server", NOT_KEPT), way("root", WRITTEN)),
        )
        assertEquals(listOf("app", "server"), asked)
    }

    @Test
    fun `refused everywhere is refused`() {
        assertEquals(SettingWrite.REFUSED, writeInTurn(way("app", REFUSED), server = null, root = null))
        assertEquals(
            SettingWrite.REFUSED,
            writeInTurn(way("app", REFUSED), way("server", REFUSED), way("root", REFUSED)),
        )
    }

    @Test
    fun `the server is not asked to turn off what it runs on`() {
        assertEquals(
            SettingWrite.WRITTEN,
            writeInTurn(way("app", REFUSED), way("server", WRITTEN), way("root", WRITTEN), endsServer = { true }),
        )
        assertEquals(listOf("app", "root"), asked)
        assertEquals(
            SettingWrite.REFUSED,
            writeInTurn(way("app", REFUSED), way("server", WRITTEN), root = null, endsServer = { true }),
        )
    }

    @Test
    fun `hiding the only debugging switch that is on stops a server started over ADB`() {
        fun environment(usb: Boolean) =
            AdbEnvironment(
                usbDebugging = usb,
                wirelessDebugging = true,
                tcpPort = AdbEnvironment.TcpPort.Unset,
                server = StartConfigPolicy.ServerKind.ADB,
            )
        assertTrue(hidingStopsShizuku(Signal.WIRELESS_DEBUGGING) { environment(usb = false) })
        assertFalse(hidingStopsShizuku(Signal.WIRELESS_DEBUGGING) { environment(usb = true) })
        assertFalse(hidingStopsShizuku(Signal.PRIVATE_DNS) { environment(usb = false) })
    }

    @Test
    fun `only what hides Developer options is blamed for it`() {
        assertEquals(DeveloperScreens.OFF, developerOptions(isHidingThem = false, DebugSwitchState.OFF))
        assertEquals(DeveloperScreens.HIDDEN_BY_SETTING, developerOptions(isHidingThem = true, DebugSwitchState.OFF))
        assertEquals(DeveloperScreens.THERE, developerOptions(isHidingThem = false, DebugSwitchState.UNKNOWN))
    }

    @Test
    fun `a switch on a screen is written off the thread that asks`() {
        val asking = Thread.currentThread()
        var writing: Thread? = null
        fun change(wanted: Boolean, isTaken: Boolean): Pair<Boolean, Boolean?> = runBlocking {
            var remembered: Boolean? = null
            val applied =
                switchAndRemember(
                    wanted,
                    write = {
                        writing = Thread.currentThread()
                        isTaken
                    },
                    remember = { remembered = it },
                )
            applied to remembered
        }
        assertEquals(true to true, change(wanted = true, isTaken = true))
        assertEquals("off is off, whatever Android says", false to false, change(wanted = false, isTaken = false))
        assertNotNull(writing)
        assertNotSame(asking, writing)
    }

    @Test
    fun `the shell's word for done comes last`() {
        assertTrue("ok".saysOk())
        assertTrue("Deleted 1 rows\nok".saysOk())
        assertFalse("java.lang.SecurityException: ok?".saysOk())
        assertFalse(null.saysOk())
    }
}
