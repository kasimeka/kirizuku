package moe.shizuku.manager.toolbox.install

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallScriptTest {
    private val work = "/data/local/tmp/kirizuku/install-1"

    private fun linesBeforeInstall(apk: String): List<String> =
        AppInstall.single(apk, AppInstall.Options(), work).lines().takeWhile { !it.startsWith("pm install") }

    @Test
    fun `a package that is already where the shell reads it is not cleared away before its install`() {
        val lines = linesBeforeInstall("$SHELL_WORKSPACE/install-1/base.apk")
        assertFalse(lines.any { it.startsWith("rm ") || it.startsWith("cp ") })
    }

    @Test
    fun `any other package is copied there first`() =
        assertTrue(linesBeforeInstall("/sdcard/app.apk").any { it.startsWith("cp '/sdcard/app.apk'") })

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
            val script = AppInstall.session(sizes, AppInstall.Options(), File(folder, "work").path)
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
