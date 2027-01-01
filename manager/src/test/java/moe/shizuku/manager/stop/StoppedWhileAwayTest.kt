package moe.shizuku.manager.stop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.BootId
import rikka.shizuku.server.ElapsedMs
import rikka.shizuku.server.LastStop

class StoppedWhileAwayTest {
    private val thisBoot = BootId.of("this-boot")
    private val stop = LastStop(thisBoot, ElapsedMs(5), stoppedBy = 0, isUntilStart = false)
    private val harakiri = stop.copy(isUntilStart = true)

    private fun LastStop.found(userId: Int = 10, startsOnBoot: Boolean = true) =
        StopMark.NONE.stoppedWhileAway(this, thisBoot, userId, startsOnBoot)

    @Test
    fun `a user who was away finds Shizuku stopped`() {
        assertEquals(StopMark.STOP, stop.found())
        assertEquals(StopMark.STOP_UNTIL_START, harakiri.found())
    }

    @Test
    fun `a restart of the phone in between ends what it ends for everybody`() {
        val before = BootId.of("the-boot-before")
        assertEquals(StopMark.NONE, stop.copy(bootId = before).found())
        assertEquals(StopMark.STOP, stop.copy(bootId = before).found(startsOnBoot = false))
        assertEquals(StopMark.STOP_UNTIL_START, harakiri.copy(bootId = before).found())
    }

    @Test
    fun `whoever stopped it has their own mark`() {
        assertEquals(StopMark.NONE, harakiri.found(userId = 0))
    }

    @Test
    fun `what the server leaves is read back, and anything else is no stop`() {
        listOf(stop, harakiri, stop.copy(bootId = null)).forEach { assertEquals(it, LastStop.parse("$it\n")) }
        listOf("", "a b c d", "boot 5 0", "boot 5 0 maybe").forEach { assertNull(LastStop.parse(it)) }
    }
}
