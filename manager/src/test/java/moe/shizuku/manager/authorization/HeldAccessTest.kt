package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.Decision
import rikka.shizuku.server.LevelDecisions
import rikka.shizuku.server.PersistedLease
import rikka.shizuku.server.PowerLevel
import rikka.shizuku.server.computeCertSha256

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

    @Test
    fun `undo on a root server gives root for a time back to an app without ADB`() {
        val signer = computeCertSha256("a".toByteArray())
        val timed = Decision.Timed(signer, PersistedLease(1, 1, "boot"))
        val before = LevelDecisions(adb = Decision.Undecided, root = timed)
        // Revoked meanwhile.
        var now = LevelDecisions(adb = Decision.Undecided, root = Decision.Undecided)
        undoBatch(
            mapOf(1 to HeldAccess.Until(9)),
            setOther = { now = now.decided(PowerLevel.ADB, Decision.Undecided) },
            give = { now = now.copy(root = timed) },
        )
        assertEquals(before, now)
    }
}
