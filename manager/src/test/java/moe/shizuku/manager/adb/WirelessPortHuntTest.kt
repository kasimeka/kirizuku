package moe.shizuku.manager.adb

import moe.shizuku.manager.start.SettingWrite
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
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
    fun `the hotspot is left out where Android refused the switch`() {
        val loopback = WirelessEnabling.Requested(HotspotRefusal.KEEP_SEARCHING)
        val hotspotFor = SettingWrite.entries.filter { loopback.afterRequest(it) == loopback }
        assertEquals(SettingWrite.entries - SettingWrite.REFUSED, hotspotFor)
    }
}
