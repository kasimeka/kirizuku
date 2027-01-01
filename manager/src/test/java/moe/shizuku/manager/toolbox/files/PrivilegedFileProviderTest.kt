package moe.shizuku.manager.toolbox.files

import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.PowerLevel

class PrivilegedFileProviderTest {
    /** Whoever got it was allowed what the shell may read, and keeps the address after a start with root. */
    @Test
    fun `only an address that was made with root is read with root`() {
        val made = listOf(PowerLevel.ROOT, PowerLevel.ADB, null)
        assertEquals(listOf(true, false, false), made.map { mayBeRead(it, now = PowerLevel.ROOT) })
        assertEquals(listOf(true, true, true), made.map { mayBeRead(it, now = PowerLevel.ADB) })
    }
}
