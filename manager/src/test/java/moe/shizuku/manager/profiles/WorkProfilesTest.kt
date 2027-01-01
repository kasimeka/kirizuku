package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkProfilesTest {
    private class Saying(private val said: String?) : Shell {
        val commands = mutableListOf<String>()

        override fun output(command: String): String? {
            commands += command
            return said
        }

        override fun ok(command: String): Boolean {
            commands += command
            return true
        }
    }

    @Test
    fun `a new profile is started`() {
        val shell = Saying("Success: created user id 11")
        assertEquals(ProfileAnswer.Done(UserId(11)), WorkProfiles(shell).create("It's work"))
        assertEquals(
            listOf("pm create-user --profileOf 0 --managed 'It'\\''s work' 2>&1", "am start-user -w 11 2>&1"),
            shell.commands,
        )
    }

    @Test
    fun `a refusal is told in Android's words`() {
        val why = "Error: couldn't create User."
        assertEquals(ProfileAnswer.Refused(why), WorkProfiles(Saying(why)).create("Work"))
        assertNull(WorkProfiles.madeUser(why))
    }

    @Test
    fun `an app that is not on the phone was not added`() {
        val profiles = WorkProfiles(Saying("android.content.pm.PackageManager\$NameNotFoundException: a.b"))
        assertEquals(
            true,
            profiles.addApp(UserId(11), requireNotNull(PackageName.parse("a.b"))) is ProfileAnswer.Refused,
        )
        val added = WorkProfiles(Saying("Package a.b installed for user: 11"))
        assertEquals(ProfileAnswer.Done(Unit), added.addApp(UserId(11), requireNotNull(PackageName.parse("a.b"))))
    }

    @Test
    fun `the end of a pause starts a profile, or waits for its lock`() {
        val shell = Saying("Success")
        fun ended(answer: String) =
            WorkProfiles(shell) { ToolAnswer.Said(listOf(answer)) }.setPaused(UserId(11), isPaused = false)
        assertEquals(ProfileAnswer.Done(false), ended("false"))
        assertEquals(emptyList<String>(), shell.commands)
        assertEquals(ProfileAnswer.Done(true), ended("true"))
        assertEquals(listOf("am start-user -w 11 2>&1"), shell.commands)
        val refused = WorkProfiles(shell) { ToolAnswer.Refused("no") }.setPaused(UserId(11), isPaused = true)
        assertEquals(ProfileAnswer.Refused("no"), refused)
    }

    @Test
    fun `a profile that Android did not start stays paused`() {
        val profiles = WorkProfiles(Saying("Error: could not start user")) { ToolAnswer.Said(listOf("true")) }
        assertEquals(true, profiles.setPaused(UserId(11), isPaused = false) is ProfileAnswer.Refused)
    }

    @Test
    fun `a manager keeps its profile, and may keep ADB out`() {
        val own = ProfilePolicy(null, blocksDebugging = false)
        assertNull(own.keepsIt)
        assertNull(own.keepsAdbOut)
        val managed = ProfilePolicy("a.island", blocksDebugging = false)
        assertEquals("a.island manages this profile, so Android's settings delete it", managed.keepsIt)
        assertNull(managed.keepsAdbOut)
        assertEquals("a.island keeps ADB out of this profile", managed.copy(blocksDebugging = true).keepsAdbOut)
    }

    @Test
    fun `the policy of each profile is read`() {
        assertEquals(
            mapOf(
                UserId(10) to ProfilePolicy("com.oasisfeng.island", blocksDebugging = true),
                UserId(11) to ProfilePolicy(null, blocksDebugging = false),
            ),
            ProfilePolicy.parse(listOf("10\tcom.oasisfeng.island\ttrue", "11\t\tfalse", "WARNING: linker")),
        )
    }

    @Test
    fun `the tool's refusal is not its answer`() {
        assertEquals(ToolAnswer.Refused("no"), ToolAnswer.parse("WARNING: linker\nrefused: no\n"))
        assertEquals(ToolAnswer.Refused(null), ToolAnswer.parse(null))
        assertEquals(ToolAnswer.Said(listOf("ok")), ToolAnswer.parse("ok"))
    }
}
