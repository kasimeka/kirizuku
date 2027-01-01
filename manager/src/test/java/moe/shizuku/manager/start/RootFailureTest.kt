package moe.shizuku.manager.start

import java.io.File
import moe.shizuku.manager.log.StarterFatal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import rikka.shizuku.server.RevokedRoot
import rikka.shizuku.server.ServerPower

class RootFailureTest {
    private fun ended(fatal: StarterFatal? = null, serverEnded: Boolean = false) =
        RootRun.Ended(spoke = true, fatal, serverEnded)

    @Test
    fun `who lost root is left for the server before it starts`() {
        assertEquals(
            "{ echo 10123 1010145 > /data/adb/.kirizuku.revoked.0 && " +
                "mv -f /data/adb/.kirizuku.revoked.0 /data/adb/kirizuku.revoked.0 || " +
                ": > /data/adb/kirizuku.revoked.0; } 2>/dev/null; starter --drop",
            rootStart("starter", drop = true, lostRoot = setOf(10_123, 1_010_145), userId = 0),
        )
        assertEquals(
            "{ rm -f /data/adb/kirizuku.revoked.10; } 2>/dev/null; starter",
            rootStart("starter", drop = false, lostRoot = emptySet(), userId = 10),
        )
        assertEquals(setOf(10_123, 1_010_145), RevokedRoot.parse("10123 1010145\n"))
        assertEquals("the disk was full", null, RevokedRoot.parse(""))
        assertEquals(emptySet<Int>(), RevokedRoot.read(File("/there/is/none")))
    }

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `the server takes what the managers of all users left`() {
        fun leave(name: String, text: String) = File(folder.root, name).writeText(text)
        assertEquals(emptySet<Int>(), RevokedRoot.read(folder.root))
        leave("kirizuku.json", "{}")
        leave("kirizuku.revoked.0", "10123\n")
        leave("kirizuku.revoked.10", "1010145\n")
        assertEquals(setOf(10_123, 1_010_145), RevokedRoot.read(folder.root))
        leave("kirizuku.revoked.11", "")
        assertEquals("one that was cut off may name anybody", null, RevokedRoot.read(folder.root))
    }

    @Test
    fun `a root server that does not answer is still taken for one`() =
        assertEquals(listOf(ServerPower.ROOT, ServerPower.ADB), listOf(true, false).map(::unsaidPower))

    @Test
    fun `a phone whose root is gone is told apart from one that never had it`() {
        assertEquals(RootFailure.NOT_THERE, rootFailure(RootRun.NoSuchProgram, workedBefore = false))
        assertEquals(RootFailure.GONE, rootFailure(RootRun.NoSuchProgram, workedBefore = true))
    }

    @Test
    fun `root that ends without a word of the starter refused`() =
        assertEquals(
            RootFailure.REFUSED,
            rootFailure(RootRun.Ended(spoke = false, fatal = null, serverEnded = false), workedBefore = true),
        )

    @Test
    fun `only the drop has a failure of its own among the starter's`() {
        assertEquals(RootFailure.CANNOT_DROP, rootFailure(ended(StarterFatal.DROP), workedBefore = true))
        assertEquals(
            setOf(RootFailure.STARTER),
            (StarterFatal.entries - StarterFatal.DROP).map { rootFailure(ended(it), workedBefore = true) }.toSet(),
        )
    }

    @Test
    fun `a server that ended at once is a failure of the starter`() =
        assertEquals(RootFailure.STARTER, rootFailure(ended(serverEnded = true), workedBefore = true))

    @Test
    fun `root that warns about something first still answered`() {
        assertTrue("WARNING: linker: unused DT entry\nroot\nok".saysRoot())
        assertTrue("root".saysRoot())
        assertFalse("".saysRoot())
        assertFalse("su: uid 10123 not allowed to su as root".saysRoot())
    }

    @Test
    fun `root that answered and is slow is no root that did not answer`() {
        fun said(script: String): String {
            val process = ProcessBuilder("sh", "-c", script).start()
            return try {
                process.saidWithin(SLOW_MS)
            } finally {
                process.destroy()
            }
        }
        assertEquals("root", said("echo root; exec sleep 30"))
        assertEquals("", said("exec sleep 30"))
        assertEquals("root\nok", said("echo root; echo ok"))
    }

    private companion object {
        const val SLOW_MS = 1_000L
    }

    @Test fun `a starter that did its work is no failure`() = assertNull(rootFailure(ended(), workedBefore = false))
}
