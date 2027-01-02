package moe.shizuku.manager.manage

import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which commands an app-op write runs: `appops set` exits 0 even when nothing changed, so the read-back decides. */
class AppOpsShellTest {

    private val op = "RUN_ANY_IN_BACKGROUND"
    private val owner = UserId(0)
    private val island = UserId(13)

    private val set = "cmd appops set --user 0 com.example.app $op deny"
    private val get = "cmd appops get --user 0 com.example.app $op"

    @Test
    fun `blocking an op sets it and reads it back`() {
        val shell = RecordingShell { if (it == get) "$op: deny" else null }

        val applied = AppOps.setOpBlocked(UserPackage(owner, "com.example.app"), op, blocked = true, shell = shell)

        assertTrue(applied)
        assertEquals(listOf(set, get), shell.commands)
    }

    @Test
    fun `a write the platform ignored is reported as not applied`() {
        val shell = RecordingShell { if (it == get) "$op: allow" else null }

        assertFalse(AppOps.setOpBlocked(UserPackage(owner, "com.example.app"), op, blocked = true, shell = shell))
    }

    @Test
    fun `many apps are set in one command and read back in another`() {
        val kept = UserPackage(owner, "com.kept")
        val bank = UserPackage(island, "com.bank")
        val dump =
            """
            Current AppOps Service state:
              Uid u13a7:
                Package com.bank:
                  $op (deny):
            """
                .trimIndent()
        val shell = RecordingShell { if (it == "dumpsys appops --op $op") dump else null }

        val modes = AppOps.setOpModes(op, listOf(kept, bank), OpMode.DENY, shell = shell)

        assertEquals(mapOf(bank to OpMode.DENY), modes)
        val both = "cmd appops set --user 0 com.kept $op deny; cmd appops set --user 13 com.bank $op deny"
        assertEquals(listOf(both, "dumpsys appops --op $op"), shell.commands)
    }

    @Test
    fun `autostart off for Island's copy is set and read in Island`() {
        val islandGet = "cmd appops get --user 13 com.bank $op"
        val shell = RecordingShell { if (it == islandGet) "$op: deny" else null }

        assertTrue(AppOps.setOpBlocked(UserPackage(island, "com.bank"), op, blocked = true, shell = shell))
        assertEquals(listOf("cmd appops set --user 13 com.bank $op deny", islandGet), shell.commands)
    }

    @Test
    fun `a package installed in one user only is denied there, with no further question`() {
        val copies =
            AppOps.deniedCopies(
                denied = setOf("com.bank", "com.gone"),
                installed = mapOf(owner to setOf("com.bank", "com.shop"), island to setOf("com.shop")),
            )
        assertEquals(setOf(UserPackage(owner, "com.bank")), copies.sure)
        assertEquals(emptySet<UserPackage>(), copies.toAsk)
    }

    @Test
    fun `a denied package installed in two users is asked of each copy`() {
        val copies =
            AppOps.deniedCopies(
                denied = setOf("com.bank"),
                installed = mapOf(owner to setOf("com.bank"), island to setOf("com.bank")),
            )
        assertEquals(emptySet<UserPackage>(), copies.sure)
        assertEquals(setOf(UserPackage(owner, "com.bank"), UserPackage(island, "com.bank")), copies.toAsk)
    }

    @Test
    fun `the denied copies are tagged with the user each is denied in`() {
        val answers =
            mapOf(
                "cmd appops query-op $op deny" to "com.bank\ncom.shop",
                "pm list packages --user 0" to "package:com.bank\npackage:com.shop",
                "pm list packages --user 13" to "package:com.bank",
                "cmd appops get --user 0 com.bank $op" to "$op: allow",
                "cmd appops get --user 13 com.bank $op" to "$op: deny",
            )
        val shell = RecordingShell { answers[it] }

        assertEquals(
            setOf(UserPackage(island, "com.bank"), UserPackage(owner, "com.shop")),
            AppOps.readOpDeniedInstalled(op, users = listOf(owner, island), shell = shell),
        )
    }

    @Test
    fun `with one user the deny query is all there is to ask`() {
        val answers =
            mapOf(
                "cmd appops query-op $op deny" to "com.bank",
                "pm list packages --user 0" to "package:com.bank",
            )
        val shell = RecordingShell { answers[it] }

        assertEquals(
            setOf(UserPackage(owner, "com.bank")),
            AppOps.readOpDeniedInstalled(op, users = listOf(owner), shell = shell),
        )
        assertEquals(answers.keys.toList(), shell.commands)
    }

    @Test
    fun `readOpModes returns sparse non-default modes across single and shared users`() {
        val bankOwner = UserPackage(owner, "com.bank")
        val bankIsland = UserPackage(island, "com.bank")
        val shopOwner = UserPackage(owner, "com.shop")
        val answers =
            mapOf(
                "cmd appops query-op $op deny" to "com.bank\ncom.shop",
                "cmd appops query-op $op ignore" to "com.shop",
                "cmd appops query-op $op allow" to "",
                "cmd appops get --user 0 com.bank $op" to "$op: allow",
                "cmd appops get --user 13 com.bank $op" to "$op: deny",
            )
        val shell = RecordingShell { answers[it] }

        val modes = AppOps.readOpModes(op, listOf(bankOwner, bankIsland, shopOwner), shell = shell)

        assertEquals(
            mapOf(
                bankOwner to OpMode.ALLOW,
                bankIsland to OpMode.DENY,
                shopOwner to OpMode.DENY,
            ),
            modes,
        )
    }

    @Test
    fun `readOpModes handles empty installed list and null shell output`() {
        val shell = RecordingShell { null }

        assertEquals(emptyMap<UserPackage, OpMode>(), AppOps.readOpModes(op, emptyList(), shell = shell))
        assertEquals(
            emptyMap<UserPackage, OpMode>(),
            AppOps.readOpModes(op, listOf(UserPackage(owner, "com.shop")), shell = shell),
        )
    }

    @Test
    fun `readOpModes uses single dumpsys appops --op pass across users and numeric uids`() {
        val before17 =
            """
            Current AppOps Service state:
              Uid 1000:
                Package android:
                  $op (allow):
              Uid u0a42:
                Package com.bank:
                  $op (allow):
                Package com.untracked:
                  $op (ignore):
              Uid u13a42:
                Package com.bank:
                  $op (ignore):
              Uid u13a99:
                Package com.shop:
                  $op (deny):
            """
                .trimIndent()
        listOf(before17, before17.replace("Current AppOps", "AppOps")).forEach(::assertReadInOnePass)
    }

    private fun assertReadInOnePass(dump: String) {
        val shell = RecordingShell { cmd -> if (cmd == "dumpsys appops --op $op") dump else null }
        val sys = UserPackage(owner, "android")
        val bankOwner = UserPackage(owner, "com.bank")
        val bankIsland = UserPackage(island, "com.bank")
        val shopIsland = UserPackage(island, "com.shop")

        val modes = AppOps.readOpModes(op, listOf(sys, bankOwner, bankIsland, shopIsland), shell = shell)

        assertEquals(listOf("dumpsys appops --op $op"), shell.commands)
        assertEquals(
            mapOf(
                sys to OpMode.ALLOW,
                bankOwner to OpMode.ALLOW,
                bankIsland to OpMode.IGNORE,
                shopIsland to OpMode.DENY,
            ),
            modes,
        )
    }
}
