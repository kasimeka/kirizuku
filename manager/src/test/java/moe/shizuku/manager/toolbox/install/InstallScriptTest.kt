package moe.shizuku.manager.toolbox.install

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import moe.shizuku.manager.files.PrivilegedFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallScriptTest {
    /** They run as root on a root server, and a link that the shell put there would lead them out of it. */
    @Test
    fun `the scripts leave the folder of the shell to the file service`() {
        val apk = "$SHELL_WORKSPACE/install-1/base.apk"
        val scripts =
            listOf(
                AppInstall.single(apk, AppInstall.Options()),
                AppInstall.session(listOf(apk to 1L), AppInstall.Options()),
            )
        for (script in scripts) assertFalse(script, Regex("""\b(rm|mkdir|cp) """).containsMatchIn(script))
    }

    @Test
    fun `only what an install left behind a day ago is removed`() {
        fun leftover(name: String, hoursOld: Int) =
            AppInstall.isLeftover(
                PrivilegedFiles.Entry(name, directory = false, size = 1, modified = 0),
                nowMs = hoursOld * 60 * 60 * 1000L,
            )
        for (name in listOf("stage-12-a b.apk", "install-1798000000000")) {
            assertTrue(name, leftover(name, hoursOld = 25))
            assertFalse(name, leftover(name, hoursOld = 24))
        }
        for (name in listOf("install-me", "stage-mine", "kirizuku")) assertFalse(name, leftover(name, hoursOld = 25))
    }

    /** Runs the script with a `pm` that writes down what it is asked, and refuses the part named [refused]. */
    private fun pmCallsOf(refused: String): List<String> {
        val folder = createTempDirectory("install").toFile()
        try {
            val calls = File(folder, "calls")
            val pm =
                """
                pm() {
                  echo "$1" >> '${calls.path}'
                  if [ "$1" = install-create ]; then echo 'Success: created install session [7]'; fi
                  [ "$1 $5" != "install-write $refused" ]
                }
                """
                    .trimIndent()
            val sizes = listOf("/x/base.apk" to 1L, "/x/split.apk" to 2L)
            val script = AppInstall.session(sizes, AppInstall.Options())
            val process = ProcessBuilder("sh", "-c", "$pm\n$script").redirectErrorStream(true).start()
            assertTrue("the script ends", process.waitFor(SCRIPT_SECONDS_MAX, TimeUnit.SECONDS))
            assertEquals(refused.isEmpty(), process.exitValue() == 0)
            return calls.readLines()
        } finally {
            val _ = folder.deleteRecursively()
        }
    }

    @Test
    fun `a package of several parts is installed whole`() =
        assertEquals(
            listOf("install-create", "install-write", "install-write", "install-commit"),
            pmCallsOf(refused = ""),
        )

    @Test
    fun `a package that lost a part is given up, not installed without it`() =
        assertEquals(
            listOf("install-create", "install-write", "install-abandon"),
            pmCallsOf(refused = "base.apk"),
        )

    private companion object {
        const val SCRIPT_SECONDS_MAX = 10L
    }
}
