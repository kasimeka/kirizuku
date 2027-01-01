package moe.shizuku.manager.adb

import moe.shizuku.manager.start.SettingWrite
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessPortHuntTest {
    private fun news(switch: DebugSwitchState, isAsking: Boolean, isUsers: Boolean = true) =
        SwitchNews.of(switch, isAsking, isUsers)

    @Test
    fun `a question about the network is left to its limit, and a later one is asked anew`() {
        assertEquals(SwitchNews.NETWORK_QUESTION, news(OFF, isAsking = false))
        assertEquals(SwitchNews.NOTHING, news(OFF, isAsking = true))
        assertEquals(SwitchNews.SEARCH, news(ON, isAsking = true))
        assertEquals("Loopback fights it", SwitchNews.NETWORK_QUESTION, news(OFF, isAsking = true, isUsers = false))
    }

    @Test
    fun `a question about the network that comes while the switch is still written is heard of once it is`() {
        var told = 0
        val news = HeldNews { told++ }
        repeat(2) { news.heard() }
        assertEquals(0, told)
        news.release(tellsOfWhatWasHeard = true)
        assertEquals(1, told)
        news.heard()
        assertEquals(2, told)
    }

    @Test
    fun `nothing is told where nothing was heard, or where it was the hunt's own doing`() {
        var told = 0
        HeldNews { told++ }.release(tellsOfWhatWasHeard = true)
        HeldNews { told++ }.apply { heard() }.release(tellsOfWhatWasHeard = false)
        assertEquals(0, told)
    }

    @Test
    fun `a port that turned out dead is looked for at once, however long the pause has grown`() {
        val grown = generateSequence(SCAN_PAUSE_MS_MIN) { ScanPace.after(null, it).pauseMs }.take(10).last()
        assertTrue(grown > AdbStarter.FRESH_PORT_TIMEOUT_MS)
        val pace = ScanPace.after(ScanNews.PORT_IS_DEAD, grown)
        assertTrue(pace.scans)
        assertTrue("another try fits in", pace.pauseMs < AdbStarter.FRESH_PORT_TIMEOUT_MS)
    }

    @Test
    fun `the hotspot is left out where Android refused the switch`() {
        val loopback = WirelessEnabling.Requested(HotspotRefusal.KEEP_SEARCHING)
        val hotspotFor = SettingWrite.entries.filter { loopback.afterRequest(it) == loopback }
        assertEquals(SettingWrite.entries - SettingWrite.REFUSED, hotspotFor)
    }
}
