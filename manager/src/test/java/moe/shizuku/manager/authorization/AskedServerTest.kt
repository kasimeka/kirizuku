package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.PowerLevel

class AskedServerTest {
    @Test
    fun `an answer is for the server that was asked about, and for no other`() {
        val asked = AskedServer("adb server", PowerLevel.ADB)
        assertEquals(listOf(true, false, false), listOf("adb server", "root server", null).map(asked::isStill))
        assertEquals(false, AskedServer(null, PowerLevel.ADB).isStill(null))
    }
}
