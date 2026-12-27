package moe.shizuku.manager.files

import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileJobRunnerTest {
    @get:Rule val folder = TemporaryFolder()

    private val runner = FileJobRunner(TempFileStore())

    private fun file(path: String, text: String): File =
        File(folder.root, path).apply {
            parentFile?.mkdirs()
            writeText(text)
        }

    private fun path(name: String): String = File(folder.root, name).path

    private fun FileJobRunner.awaitState(id: Int, wanted: (FileJobRunner.JobState) -> Boolean): FileJobRunner.JobState {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(STATE_SECONDS_MAX)
        while (System.nanoTime() < deadline) {
            val state = status(OWNER, id)
            if (wanted(state)) return state
            Thread.onSpinWait()
        }
        error("still ${status(OWNER, id)}")
    }

    private fun FileJobRunner.awaitEnd(id: Int) =
        awaitState(id) {
            it is FileJobRunner.JobState.Done ||
                it is FileJobRunner.JobState.Cancelled ||
                it is FileJobRunner.JobState.Failed
        }

    private fun startCopyWithConflict(): Int {
        val source = file("from/a.txt", "new")
        file("into/a.txt", "old")
        val id = requireNotNull(runner.start(OWNER, FileJobRunner.Request.Copy(listOf(source.path), path("into"))))
        val _ = runner.awaitState(id) { it is FileJobRunner.JobState.Conflict }
        return id
    }

    private fun checkResolved(action: ConflictPlan.Action, expected: Map<String, String>) {
        val id = startCopyWithConflict()
        assertTrue(runner.resolveConflict(OWNER, id, ConflictPlan.Decision(action, ConflictPlan.Scope.THIS_ITEM)))
        val _ = runner.awaitEnd(id)
        assertEquals(expected, File(folder.root, "into").listFiles().orEmpty().associate { it.name to it.readText() })
    }

    @Test
    fun `a conflict waits and replacing puts the new file in place`() =
        checkResolved(ConflictPlan.Action.REPLACE, mapOf("a.txt" to "new"))

    @Test fun `a skipped file stays as it was`() = checkResolved(ConflictPlan.Action.SKIP, mapOf("a.txt" to "old"))

    @Test
    fun `keeping both gives the new file a free name`() =
        checkResolved(ConflictPlan.Action.KEEP_BOTH, mapOf("a.txt" to "old", "a (1).txt" to "new"))

    @Test
    fun `a job that waits for an answer can be cancelled`() {
        val id = startCopyWithConflict()
        assertTrue(runner.cancel(OWNER, id))
        assertEquals(FileJobRunner.JobState.Cancelled(FileJobRunner.Op.COPY, 0, 0), runner.awaitEnd(id))
        assertEquals("old", File(path("into/a.txt")).readText())
        assertFalse(runner.cancel(OWNER, id))
    }

    @Test
    fun `nobody but its owner sees, answers or cancels a job`() {
        val id = startCopyWithConflict()
        val replace = ConflictPlan.Decision(ConflictPlan.Action.REPLACE, ConflictPlan.Scope.THIS_ITEM)
        assertEquals(FileJobRunner.JobState.Unknown, runner.status("stranger", id))
        assertFalse(runner.resolveConflict("stranger", id, replace))
        assertFalse(runner.cancel("stranger", id))
        assertTrue(runner.cancel(OWNER, id))
    }

    private fun save(name: String, onConflict: ConflictPlan.Action, open: () -> InputStream) =
        runner.perform(
            FileJobRunner.Request.Save(listOf(FileJobRunner.Incoming(name, open)), folder.root.path),
            onConflict,
        )

    @Test
    fun `a file from another app is saved under the name it was given`() {
        val state = save("new.txt", ConflictPlan.Action.SKIP) { "hello".byteInputStream() }
        assertEquals(FileJobRunner.JobState.Done(FileJobRunner.Op.SAVE, 1, 0), state)
        assertEquals("hello", File(path("new.txt")).readText())
    }

    @Test
    fun `a file saved over itself keeps its content`() {
        val same = file("a.txt", "mine")
        val _ = save("a.txt", ConflictPlan.Action.REPLACE) { same.inputStream() }
        assertEquals("mine", same.readText())
    }

    @Test
    fun `a file that stops coming leaves nothing behind`() {
        val broken =
            object : InputStream() {
                override fun read(): Int = throw java.io.IOException("gone")
            }
        val state = save("half.bin", ConflictPlan.Action.SKIP) { broken }
        assertEquals(FileJobRunner.JobState.Failed(FileJobRunner.Op.SAVE, "gone"), state)
        assertFalse(File(path("half.bin")).exists())
    }

    /** Files whose content does not come before [open] says so. */
    private class SlowStore(val open: CountDownLatch) : FileStore by TempFileStore() {
        override fun read(path: String): InputStream {
            assertTrue(open.await(STATE_SECONDS_MAX, TimeUnit.SECONDS))
            return File(path).inputStream()
        }
    }

    @Test
    fun `a file that is cancelled halfway is not left behind`() {
        val open = CountDownLatch(1)
        val slow = FileJobRunner(SlowStore(open))
        val source = file("a.txt", "new")
        val id =
            requireNotNull(
                slow.start(
                    OWNER,
                    FileJobRunner.Request.Copy(listOf(source.path), path("into").also { File(it).mkdir() }),
                )
            )
        assertTrue(slow.cancel(OWNER, id))
        open.countDown()
        val _ = slow.awaitEnd(id)
        assertFalse(File(path("into/a.txt")).exists())
        assertTrue(source.exists())
    }

    @Test
    fun `there are only so many jobs at once, and one that ends makes room`() {
        val open = CountDownLatch(1)
        val slow = FileJobRunner(SlowStore(open))
        val source = file("a.txt", "new").path
        fun start(target: Int) =
            slow.start(OWNER, FileJobRunner.Request.Copy(listOf(source), path("into$target").also { File(it).mkdir() }))
        val ids = (1..FileJobRunner.JOBS_MAX).map { requireNotNull(start(it)) }
        assertNull(start(0))
        open.countDown()
        val _ = slow.awaitEnd(ids.first())
        assertNotNull(start(0))
        ids.drop(1).forEach { id ->
            val _ = slow.awaitEnd(id)
        }
    }

    @Test
    fun `an archive comes back out as it went in, without what a link leads to`() {
        file("docs/a.txt", "alpha")
        file("docs/deep/b.txt", "beta")
        java.nio.file.Files.createSymbolicLink(File(path("docs/link")).toPath(), file("secret.txt", "secret").toPath())
        for (format in listOf(ArchiveCodec.Format.ZIP, ArchiveCodec.Format.TAR_GZ)) {
            val archive = path("${format.wire}.bin")
            val packed =
                runner.perform(
                    FileJobRunner.Request.Archive(listOf(path("docs")), archive, format),
                    ConflictPlan.Action.SKIP,
                )
            assertEquals(1, (packed as FileJobRunner.JobState.Done).skippedCount)
            val out = path("out-${format.wire}")
            val _ = runner.perform(FileJobRunner.Request.Extract(archive, out, format), ConflictPlan.Action.SKIP)
            val found =
                File(out).walk().filter { it.isFile }.associate { it.relativeTo(File(out)).path to it.readText() }
            assertEquals(mapOf("docs/a.txt" to "alpha", "docs/deep/b.txt" to "beta"), found)
        }
    }

    private companion object {
        const val OWNER = "files"
        const val STATE_SECONDS_MAX = 10L
    }
}
