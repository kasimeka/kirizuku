package moe.shizuku.manager.start

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `the shell's word for done comes last`() {
        assertTrue("ok".saysOk())
        assertTrue("Deleted 1 rows\nok".saysOk())
        assertFalse("java.lang.SecurityException: ok?".saysOk())
        assertFalse(null.saysOk())
    }
}
