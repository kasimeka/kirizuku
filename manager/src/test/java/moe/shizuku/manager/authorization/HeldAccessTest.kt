package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test

class HeldAccessTest {
    private val held = mapOf(1 to HeldAccess.None, 2 to HeldAccess.Permanent, 3 to HeldAccess.Until(9))

    @Test
    fun `what could not be read is changed all the same, and never undone`() {
        val unread = mapOf(4 to HeldAccess.Unknown)
        for (grant in listOf(true, false)) assertEquals(unread, unread.changedBy(grant))
        assertEquals(held, (held + unread).undone())
    }

    @Test
    fun `undo of allowing all leaves out what was allowed for good already`() =
        assertEquals(held - 2, held.changedBy(grant = true))

    @Test
    fun `undo of revoking all leaves out what had nothing`() = assertEquals(held - 1, held.changedBy(grant = false))
}
