package moe.shizuku.manager.toolbox.activities

import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Test

/** Another user's activity is started by the shell in that user; this app can only start its own user's. */
class ActivitiesShellTest {

    private val island = UserId(13)
    private val main = Activities.Activity("com.bank", "com.bank.Main", null, exported = true, launcher = false)
    private val start = "am start --user 13 -n 'com.bank/com.bank.Main' 2>&1"

    @Test
    fun `an Island app's activity is started in Island`() {
        val shell = RecordingShell { if (it == start) "Starting: Intent { cmp=com.bank/.Main }" else null }

        assertEquals(Activities.Outcome.STARTED, ActivitiesInUser.start(main, island, shell))
        assertEquals(listOf(start), shell.commands)
    }

    @Test
    fun `a start the platform refused is reported as refused`() {
        val shell = RecordingShell {
            "Starting: Intent { cmp=com.bank/.Main }\n" +
                "Exception occurred while executing 'start':\njava.lang.SecurityException: Permission Denial"
        }

        assertEquals(Activities.Outcome.REFUSED, ActivitiesInUser.start(main, island, shell))
    }

    @Test
    fun `no answer at all is no shell`() {
        assertEquals(Activities.Outcome.NO_SHELL, ActivitiesInUser.start(main, island, RecordingShell()))
    }

    @Test
    fun `another user's app offers only its exported activities`() {
        val hidden = main.copy(name = "com.bank.Internal", exported = false)
        val listed = listOf(main, hidden)

        assertEquals(listOf(main), ActivitiesInUser.offered(listed, island))
        assertEquals(listed, ActivitiesInUser.offered(listed, UserId.self()))
    }
}
