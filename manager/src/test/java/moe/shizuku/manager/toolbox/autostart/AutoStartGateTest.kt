package moe.shizuku.manager.toolbox.autostart

import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The autostart switch arms and disarms every user's copies on the list, each in its own user. */
class AutoStartGateTest {

    private val op = AutoStartGate.OP
    private val main = UserPackage(UserId(0), "com.shop")
    private val work = UserPackage(UserId(13), "com.bank")

    @Before
    fun storage() {
        ShizukuSettings.initialize(FakePreferences())
    }

    @Test
    fun `arming denies every kept copy in its own user`() {
        BlockedGates.setKept("AUTOSTART", setOf(main, work))
        BlockedGates.setEnabled("AUTOSTART", false)
        val shell = RecordingShell { if (it.startsWith("cmd appops get")) "$op: deny" else null }

        assertTrue(AutoStartGate.setOn(true, shell))
        assertTrue(AutoStartGate.isOn())
        assertEquals(
            setOf("cmd appops set --user 0 com.shop $op deny", "cmd appops set --user 13 com.bank $op deny"),
            shell.commands.filter { it.startsWith("cmd appops set") }.toSet(),
        )
    }

    @Test
    fun `disarming allows each denied copy in its own user and keeps them for later`() {
        val answers =
            mapOf(
                "cmd appops query-op $op deny" to "com.shop\ncom.bank",
                "pm list packages --user 0" to "package:com.shop",
                "pm list packages --user 13" to "package:com.bank",
            )
        val shell = RecordingShell {
            answers[it] ?: if (it.startsWith("cmd appops get")) "$op: allow" else null
        }

        assertTrue(AutoStartGate.setOn(false, shell, users = { listOf(UserId(0), UserId(13)) }))
        assertEquals(
            setOf("cmd appops set --user 0 com.shop $op allow", "cmd appops set --user 13 com.bank $op allow"),
            shell.commands.filter { it.startsWith("cmd appops set") }.toSet(),
        )
        assertEquals(setOf(main, work), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `disarming again keeps those that the first time let go`() {
        assertFalse(BlockedGates.set("AUTOSTART", false, { setOf(main, work) }) { app, _ -> app == main })
        assertTrue(BlockedGates.isEnabled("AUTOSTART"))
        assertTrue(BlockedGates.set("AUTOSTART", false, { setOf(work) }) { _, _ -> true })
        assertEquals(setOf(main, work), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `an app the user let go while the list was on does not come back`() {
        assertTrue(BlockedGates.set("AUTOSTART", false, { setOf(main, work) }) { _, _ -> true })
        assertTrue(BlockedGates.set("AUTOSTART", true, { error("not read") }) { _, _ -> true })
        assertTrue(BlockedGates.set("AUTOSTART", false, { setOf(work) }) { _, _ -> true })
        assertEquals(setOf(work), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `an app the platform refused stays on the list until the user decides`() {
        BlockedGates.setKept("AUTOSTART", setOf(main, work))
        BlockedGates.setEnabled("AUTOSTART", false)
        assertFalse(BlockedGates.set("AUTOSTART", true, { error("not read") }) { app, _ -> app == main })
        assertTrue(BlockedGates.isEnabled("AUTOSTART"))
        assertEquals(false, BlockedGates.keepWhileOff("AUTOSTART", listOf(main), block = false))
        assertTrue(BlockedGates.settle("AUTOSTART", main, block = false) { true })
        assertTrue(BlockedGates.set("AUTOSTART", false, { emptySet() }) { _, _ -> true })
        assertEquals(setOf(work), BlockedGates.kept("AUTOSTART"))
        assertTrue(BlockedGates.keepWhileOff("AUTOSTART", listOf(work), block = false))
        assertEquals(emptySet<UserPackage>(), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `a list that cannot be read is neither let go nor forgotten`() {
        BlockedGates.setKept("AUTOSTART", setOf(main))
        assertFalse(BlockedGates.set("AUTOSTART", false, { null }) { _, _ -> error("nothing to let go") })
        assertTrue(BlockedGates.isEnabled("AUTOSTART"))
        assertEquals(setOf(main), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `a gate that is on stays on when an app refuses again`() {
        BlockedGates.setKept("AUTOSTART", setOf(main, work))
        BlockedGates.setEnabled("AUTOSTART", false)
        repeat(2) {
            assertFalse(BlockedGates.set("AUTOSTART", true, { error("not read") }) { app, _ -> app == main })
            assertTrue(BlockedGates.isEnabled("AUTOSTART"))
        }
        assertTrue(BlockedGates.set("AUTOSTART", false, { setOf(main) }) { _, _ -> true })
        assertEquals(setOf(main, work), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `an uninstalled app keeps no gate from being armed`() {
        BlockedGates.setKept("AUTOSTART", setOf(work))
        BlockedGates.setEnabled("AUTOSTART", false)
        assertTrue(
            BlockedGates.set("AUTOSTART", true, { error("not read") }, isGone = { it == work }) { _, _ -> false }
        )
        assertTrue(BlockedGates.isEnabled("AUTOSTART"))
        assertTrue(BlockedGates.set("AUTOSTART", false, { emptySet() }) { _, _ -> true })
        assertEquals(emptySet<UserPackage>(), BlockedGates.kept("AUTOSTART"))
    }

    @Test
    fun `a choice made elsewhere while the gate is off is what it is armed with`() {
        BlockedGates.setKept("AUTOSTART", setOf(main))
        BlockedGates.setEnabled("AUTOSTART", false)
        assertTrue(BlockedGates.settle("AUTOSTART", main, block = false) { true })
        assertTrue(BlockedGates.settle("AUTOSTART", work, block = true) { true })
        assertFalse(BlockedGates.settle("AUTOSTART", main, block = true) { false })
        assertEquals(setOf(work), BlockedGates.kept("AUTOSTART"))
    }
}
