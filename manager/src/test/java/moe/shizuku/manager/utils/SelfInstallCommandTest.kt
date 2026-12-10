package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test

/** The server's self-update reaches only the user kirizuku runs in, never every user on the phone. */
class SelfInstallCommandTest {

    @Test
    fun `the update names the user it is for`() {
        assertEquals("pm install -r -d --user 0 -S 13156235", selfInstallCommand(13_156_235, userId = 0))
        assertEquals("pm install -r -d --user 10 -S 1", selfInstallCommand(1, userId = 10))
    }
}
