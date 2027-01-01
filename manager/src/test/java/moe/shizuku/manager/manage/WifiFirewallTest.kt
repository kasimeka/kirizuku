package moe.shizuku.manager.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiFirewallTest {
    @Test
    fun `the rules for wi-fi read back as they were written`() {
        val listing =
            "-N KIRI_FW\n" +
                "-A KIRI_FW -o wlan+ -m owner --uid-owner 10123 -j REJECT --reject-with icmp-port-unreachable\n" +
                "-A KIRI_FW -o wlan+ -m owner --uid-owner 1310200 -j REJECT --reject-with icmp-port-unreachable"
        assertEquals(setOf(10_123, 1_310_200), WifiFirewall.uidsIn(listing, "KIRI_FW"))
        assertEquals(emptySet<Int>(), WifiFirewall.uidsIn("-N KIRI_FW", "KIRI_FW"))
        assertNull(WifiFirewall.uidsIn("iptables: No chain/target/match by that name.", "KIRI_FW"))
        assertNull(WifiFirewall.uidsIn(null, "KIRI_FW"))
    }

    @Test
    fun `only the own chain is written`() {
        val script = WifiFirewall.script("iptables", setOf(10_123), "KIRI_FW")
        assertTrue("--noflush" in script)
        assertTrue("-A KIRI_FW -o wlan+ -m owner --uid-owner 10123 -j REJECT" in script)
        assertFalse(" -F" in script)
    }
}
