package moe.shizuku.manager.adb

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.shizuku.manager.log.Collected
import moe.shizuku.manager.log.FakeFiles
import moe.shizuku.manager.log.FakeHost
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.log.Process
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RecordingLogcat
import moe.shizuku.manager.log.ServerWatch
import moe.shizuku.manager.log.Spooled
import moe.shizuku.manager.log.StarterExit
import moe.shizuku.manager.log.StarterOutcome
import moe.shizuku.manager.log.StarterRun
import moe.shizuku.manager.log.decode
import moe.shizuku.manager.log.parseStored
import moe.shizuku.manager.log.store
import moe.shizuku.manager.log.validate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The starter's spool, as the native starter writes it: its host tests render this sample from the same records and
 * fail when it differs. Read here as kirizuku collects it, beside the starter's stdout lines' own tests.
 */
class StarterSpoolTest {

    // Beside the starter that writes it, like the other natives' samples.
    private val spool = File("src/main/rust/starter/starter-spool.jsonl").readText()

    /** Late enough for neither sample record to have aged out. */
    private fun host() = FakeHost(wallMs = 1_800_000_100_000L)

    @Test
    fun `every line the starter writes matches the schema file`() {
        val schema = Json.parseToJsonElement(File("../docs/log-schema.json").readText()).jsonObject
        spool
            .lines()
            .filter { it.isNotEmpty() }
            .forEach { line ->
                val problems = validate(Json.parseToJsonElement(line).jsonObject, schema)
                assertTrue("$line: $problems", problems.isEmpty())
            }
    }

    @Test
    fun `the starter's records read back as its runs, under the starter`() {
        val decoded = spool.lines().mapNotNull(::parseStored).map { checkNotNull(decode(it.body)) }
        decoded.forEach { assertEquals(Process.STARTER, it.envelope.process) }
        assertEquals(
            listOf(
                StarterRun(
                    uid = 2000,
                    oldServersFound = 0,
                    oldServersKilled = 0,
                    oldServersUnkillable = 0,
                    outcome = StarterOutcome.FAILED,
                    exitCode = StarterExit.APK_PATH,
                    error = "access: ENOENT",
                    app = PackageName("moe.shizuku.privileged.api"),
                    apkPath = "/data/app/gone/base.apk",
                ),
                StarterRun(
                    uid = 2000,
                    dropped = false,
                    ksuNoEscape = false,
                    oldServersFound = 2,
                    oldServersKilled = 1,
                    oldServersUnkillable = 1,
                    serverPid = 9876,
                    execAttempts = 1,
                    serverWatch = ServerWatch.RUNNING,
                    watchedMs = 3000,
                    outcome = StarterOutcome.STARTED,
                    exitCode = StarterExit.SUCCESS,
                    app = PackageName("moe.shizuku.privileged.api"),
                    apkPath = "/data/app/~~t/moe.shizuku.privileged.api-h/base.apk",
                    stdoutLog = "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/starter.log",
                ),
            ),
            decoded.map { it.record },
        )
    }

    @Test
    fun `collected under the starter's own cursor, the failed start mirrored late, and each shown as one line`() {
        val files = FakeFiles()
        val logcat = RecordingLogcat()
        val store = store(files, logcat, host())
        assertEquals(2, store.collect(Spooled.STARTER, spool))
        assertEquals(Collected(RecordId(42), "starter_run"), files.cursors[Spooled.STARTER])
        assertEquals(null, files.cursors[Spooled.SERVER])
        assertEquals(0, store.collect(Spooled.STARTER, spool))

        val late = logcat.written.single().second
        assertEquals("41", Json.parseToJsonElement(late).jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals("true", Json.parseToJsonElement(late).jsonObject.getValue("mirrored_late").jsonPrimitive.content)

        assertEquals(
            listOf(
                "the starter failed (exit: apk_path, error: access: ENOENT)",
                "the starter started the server (exit: success, server: running, after ms: 3000, old servers killed: 1)",
            ),
            store.entries().map { it.line },
        )
    }

    @Test
    fun `a starter cursor the spool has since dropped takes the whole spool`() {
        val files = FakeFiles()
        files.cursors[Spooled.STARTER] = Collected(RecordId(7), "starter_run")
        assertEquals(2, store(files, host = host()).collect(Spooled.STARTER, spool))
    }
}
