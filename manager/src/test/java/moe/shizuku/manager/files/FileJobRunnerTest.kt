package moe.shizuku.manager.files

import java.io.File
import java.io.InputStream
import java.lang.reflect.Proxy
import java.nio.file.Files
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

    @Test
    fun `names that another user's storage refuses are left out, and the rest arrives`() {
        val work = "/storage/emulated/10"
        val temporary = TempFileStore()
        val store =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FileStore::class.java)) { _, method, args ->
                val there = args.orEmpty().map { if (it is String) it.replace(work, path("work")) else it }
                method.invoke(temporary, *there.toTypedArray())
            } as FileStore
        val sources = listOf(file("from/.nomedia", "x"), file("from/a.jpg", "a"), file("from/dir/b", "b").parentFile)
        val _ = file("from/dir/.hidden", "x")
        val _ = File(path("work")).mkdirs()
        val jobs = FileJobRunner(store)
        val id = requireNotNull(jobs.start(OWNER, FileJobRunner.Request.Copy(sources.mapNotNull { it?.path }, work)))
        assertTrue(jobs.awaitEnd(id) is FileJobRunner.JobState.Done)
        val arrived = File(path("work")).walk().filter { it.isFile }.map { it.name }.toSet()
        assertEquals(setOf("a.jpg", "b"), arrived)
    }

    @Test
    fun `a link in a folder is neither followed nor lost`() {
        val secret = file("other/secret.txt", "secret")
        val _ = file("from/app/a.txt", "a")
        val link = Files.createSymbolicLink(File(folder.root, "from/app/link").toPath(), secret.toPath())
        val id = requireNotNull(runner.start(OWNER, FileJobRunner.Request.Copy(listOf(path("from/app")), path("into"))))
        assertEquals(1, (runner.awaitEnd(id) as FileJobRunner.JobState.Done).skippedCount)
        assertEquals(listOf("a.txt"), File(folder.root, "into/app").list()?.toList())
        assertTrue(Files.isSymbolicLink(link))
    }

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
    fun `a job that waited does not go on with another server`() {
        var server = Any()
        val runner = FileJobRunner(TempFileStore(), serverNow = { server })
        file("into/a.txt", "old")
        val sources = listOf(file("from/a.txt", "new"), file("from/secret.txt", "secret")).map { it.path }
        val id = requireNotNull(runner.start(OWNER, FileJobRunner.Request.Copy(sources, path("into"))))
        val _ = runner.awaitState(id) { it is FileJobRunner.JobState.Conflict }
        server = Any()
        val skip = ConflictPlan.Decision(ConflictPlan.Action.SKIP, ConflictPlan.Scope.THIS_ITEM)
        assertTrue(runner.resolveConflict(OWNER, id, skip))
        assertTrue(runner.awaitEnd(id) is FileJobRunner.JobState.Failed)
        assertEquals(listOf("a.txt"), File(path("into")).list().orEmpty().toList())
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

    private class BrokenStream : InputStream() {
        override fun read(): Int = throw java.io.IOException("gone")
    }

    @Test
    fun `a file that stops coming leaves nothing behind`() {
        val state = save("half.bin", ConflictPlan.Action.SKIP) { BrokenStream() }
        assertEquals(FileJobRunner.JobState.Failed(FileJobRunner.Op.SAVE, "gone"), state)
        assertFalse(File(path("half.bin")).exists())
    }

    @Test
    fun `what a file was to replace stays when the new one stops coming`() {
        val old = file("a.txt", "old")
        val broken = java.io.SequenceInputStream("ne".byteInputStream(), BrokenStream())
        assertEquals(
            FileJobRunner.JobState.Failed(FileJobRunner.Op.SAVE, "gone"),
            save("a.txt", ConflictPlan.Action.REPLACE) { broken },
        )
        assertEquals("old", old.readText())
        assertEquals(listOf("a.txt"), folder.root.list().orEmpty().asList())
    }

    @Test
    fun `a folder that is moved over another takes its place whole`() {
        file("from/docs/new.txt", "new")
        file("into/docs/old.txt", "old")
        val request = FileJobRunner.Request.Move(listOf(path("from/docs")), path("into"))
        val state = runner.perform(request, ConflictPlan.Action.REPLACE)
        assertEquals(FileJobRunner.JobState.Done(FileJobRunner.Op.MOVE, 1, 0), state)
        assertEquals(listOf("docs"), File(path("into")).list().orEmpty().asList())
        assertEquals(listOf("new.txt"), File(path("into/docs")).list().orEmpty().asList())
        assertFalse(File(path("from/docs")).exists())
    }

    /** Refuses, or fails, the renames that [refuses] names. */
    private class StubbornStore(private val refuses: (from: String, to: String) -> Boolean?) :
        FileStore by TempFileStore() {
        override fun rename(from: String, to: String): Boolean =
            when (refuses(from, to)) {
                null -> File(from).renameTo(File(to))
                true -> false
                false -> throw java.io.IOException("disconnected")
            }
    }

    /** Whatever goes wrong, both folders have what they had, and nothing is left beside them. */
    private fun checkFailedMove(refuses: (from: String, to: String) -> Boolean?) {
        file("from/docs/new.txt", "new")
        file("into/docs/old.txt", "old")
        val request = FileJobRunner.Request.Move(listOf(path("from/docs")), path("into"))
        val state = FileJobRunner(StubbornStore(refuses)).perform(request, ConflictPlan.Action.REPLACE)
        assertTrue("$state", state is FileJobRunner.JobState.Failed)
        assertEquals("new", File(path("from/docs/new.txt")).readText())
        assertEquals("old", File(path("into/docs/old.txt")).readText())
        assertEquals(listOf("docs"), File(path("into")).list().orEmpty().asList())
    }

    @Test
    fun `a folder that cannot be moved out of the way costs neither folder`() = checkFailedMove { from, _ ->
        true.takeIf { from == path("into/docs") }
    }

    @Test
    fun `a move that breaks off between its two steps costs neither folder`() = checkFailedMove { from, to ->
        false.takeIf { to == path("into/docs") && File(from, "new.txt").exists() }
    }

    @Test
    fun `a file that is moved to another disk over one there is copied in its place`() {
        val source = file("from/a.txt", "new")
        file("into/a.txt", "old")
        val request = FileJobRunner.Request.Move(listOf(source.path), path("into"))
        val state =
            FileJobRunner(StubbornStore { from, _ -> true.takeIf { from == source.path } })
                .perform(request, ConflictPlan.Action.REPLACE)
        assertEquals(FileJobRunner.JobState.Done(FileJobRunner.Op.MOVE, 1, 0), state)
        assertEquals("new", File(path("into/a.txt")).readText())
        assertFalse(source.exists())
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
