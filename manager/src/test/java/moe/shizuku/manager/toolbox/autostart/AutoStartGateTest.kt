package moe.shizuku.manager.toolbox.autostart

import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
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
}
