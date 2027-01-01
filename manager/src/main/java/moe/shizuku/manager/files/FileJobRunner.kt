package moe.shizuku.manager.files

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.utils.OwnedJobs
import moe.shizuku.manager.utils.WithoutRoot
import rikka.shizuku.Shizuku

/**
 * Cancellable background file jobs with an explicit [JobState] sum type and conflict pause/resume. A job is known only
 * to the [start] caller's `owner`.
 *
 * A job goes on with the server it began under, [serverNow], and with no other: what was allowed over ADB was not
 * allowed as root, and a job that waits for an answer can outlive its server.
 */
class FileJobRunner(private val store: FileStore, private val serverNow: () -> Any? = { null }) {
    enum class Op(val wire: String) {
        COPY("copy"),
        MOVE("move"),
        DELETE("delete"),
        ARCHIVE("archive"),
        EXTRACT("extract"),
        SAVE("save"),
    }

    sealed interface Request {
        val op: Op

        data class Copy(val sources: List<String>, val into: String) : Request {
            override val op = Op.COPY
        }

        data class Move(val sources: List<String>, val into: String) : Request {
            override val op = Op.MOVE
        }

        data class Delete(val sources: List<String>) : Request {
            override val op = Op.DELETE
        }

        data class Archive(val sources: List<String>, val dest: String, val format: ArchiveCodec.Format) : Request {
            override val op = Op.ARCHIVE
        }

        data class Extract(val archive: String, val into: String, val format: ArchiveCodec.Format) : Request {
            override val op = Op.EXTRACT
        }

        data class Save(val files: List<Incoming>, val into: String) : Request {
            override val op = Op.SAVE
        }
    }

    /** A file that another app hands over, to be called [name]. */
    class Incoming(val name: String, val open: () -> InputStream)

    sealed interface JobState {
        /** Not a job of the one who asks, or one forgotten since it ended. */
        data object Unknown : JobState

        sealed interface Known : JobState {
            val op: Op
        }

        data class Running(
            override val op: Op,
            val doneCount: Int,
            val totalCount: Int,
            val bytesDone: Long,
            val currentName: String,
        ) : Known

        data class Conflict(
            override val op: Op,
            val source: String,
            val dest: String,
            val kind: ConflictPlan.ConflictKind,
        ) : Known

        data class Done(override val op: Op, val changedCount: Int, val skippedCount: Int) : Known

        /** Stopped on request; what was changed until then stays. */
        data class Cancelled(override val op: Op, val changedCount: Int, val skippedCount: Int) : Known

        data class Failed(override val op: Op, val message: String) : Known
    }

    private class ConflictWaiter(
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var decision: ConflictPlan.Decision? = null,
    )

    private class Job(val request: Request, val server: Any?) {
        val cancelled = AtomicBoolean(false)

        val changes = Changes()

        @Volatile
        var state: JobState = JobState.Running(request.op, 0, 0, 0L, "")
            set(value) {
                field = value
                changes.mark()
            }

        val pendingConflict = AtomicReference<ConflictWaiter?>(null)
        val buffer = ByteArray(ConflictPlan.COPY_BUFFER_BYTES)
        var changed = 0
        var skipped = 0
        var bytesDone = 0L
        var decisionForAll: ConflictPlan.Decision? = null

        val isOver: Boolean
            get() =
                when (state) {
                    is JobState.Done,
                    is JobState.Cancelled,
                    is JobState.Failed,
                    JobState.Unknown -> true
                    is JobState.Running,
                    is JobState.Conflict -> false
                }
    }

    /** Asked for at each use, and refused once another server runs. */
    private val Job.files: FileStore
        get() = if (serverNow() === server) store else throw IOException("Shizuku was stopped or started meanwhile")

    private val jobs = OwnedJobs<Job>(JOBS_MAX) { it.isOver }

    /** The id of the job, or null when [JOBS_MAX] run already. */
    fun start(owner: String, request: Request): Int? {
        val job = Job(request, serverNow())
        val id = jobs.add(owner, job) ?: return null
        thread(name = "kiri-file-job-$id", isDaemon = true, block = WithoutRoot.carried { run(job) })
        return id
    }

    /** Does it on this thread, with one answer for everything in the way. */
    fun perform(request: Request, onConflict: ConflictPlan.Action): JobState {
        val job = Job(request, serverNow())
        job.decisionForAll = ConflictPlan.Decision(onConflict, ConflictPlan.Scope.APPLY_ALL)
        run(job)
        return job.state
    }

    fun status(owner: String, id: Int): JobState = jobs.find(owner, id)?.state ?: JobState.Unknown

    /** Null for what [status] calls unknown. */
    fun followed(owner: String, id: Int): Followed? =
        jobs.find(owner, id)?.let { Followed.Changing(it.changes) { it.isOver } }

    /** False when the job waits for no decision. */
    fun resolveConflict(owner: String, id: Int, decision: ConflictPlan.Decision): Boolean {
        val waiter = jobs.find(owner, id)?.pendingConflict?.getAndSet(null) ?: return false
        waiter.decision = decision
        waiter.latch.countDown()
        return true
    }

    fun cancel(owner: String, id: Int): Boolean {
        val job = jobs.find(owner, id)?.takeUnless { it.isOver } ?: return false
        job.cancelled.set(true)
        job.pendingConflict.getAndSet(null)?.latch?.countDown()
        return true
    }

    @Suppress("TooGenericExceptionCaught") // Whatever stops a file job is shown as its outcome.
    private fun run(job: Job) {
        val op = job.request.op
        job.state =
            try {
                when (val request = job.request) {
                    is Request.Delete ->
                        job.eachOf(request.sources) { source ->
                            job.files.delete(source, recursive = true)
                            true
                        }
                    is Request.Copy -> job.eachOf(request.sources) { job.transfer(it, request.into, move = false) }
                    is Request.Move -> job.eachOf(request.sources) { job.transfer(it, request.into, move = true) }
                    is Request.Archive -> job.archive(request)
                    is Request.Extract -> job.extract(request)
                    is Request.Save -> job.eachOf(request.files, { it.name }) { job.save(it, request.into) }
                }
                if (job.cancelled.get()) {
                    JobState.Cancelled(op, job.changed, job.skipped)
                } else {
                    JobState.Done(op, job.changed, job.skipped)
                }
            } catch (e: Exception) {
                JobState.Failed(op, e.message ?: e.javaClass.simpleName)
            }
    }

    private fun Job.progress(done: Int, total: Int, name: String) {
        state = JobState.Running(request.op, done, total, bytesDone, name)
    }

    private fun Job.eachOf(sources: List<String>, change: (String) -> Boolean) =
        eachOf(sources, { File(it).name }, change)

    private fun <T> Job.eachOf(items: List<T>, nameOf: (T) -> String, change: (T) -> Boolean) {
        for ((index, item) in items.withIndex()) {
            if (cancelled.get()) return
            progress(index, items.size, nameOf(item))
            if (change(item)) changed++ else if (!cancelled.get()) skipped++
        }
    }

    /** Opened before anything is replaced: what is in the way may be the very file that was handed over. */
    private fun Job.save(incoming: Incoming, into: String): Boolean =
        incoming.open().use { content ->
            val wanted = FsPath.join(into, incoming.name)
            if (isRefused(wanted)) return false
            val existing = files.statRich(wanted)
            val action =
                if (existing == null) ConflictPlan.Action.REPLACE
                else decide(incoming.name, wanted, ConflictPlan.classify(false, existing.opensAsDirectory))
            val dest =
                when (action) {
                    null,
                    ConflictPlan.Action.SKIP -> return false
                    ConflictPlan.Action.KEEP_BOTH,
                    ConflictPlan.Action.MERGE -> freeName(into, incoming.name)
                    ConflictPlan.Action.REPLACE -> wanted
                }
            put(dest) { part -> files.write(part).use { pump(content, it) } }
        }

    /** False when [source] stayed where it was. */
    private fun Job.transfer(source: String, into: String, move: Boolean): Boolean {
        if (cancelled.get()) return false
        val name = File(source).name
        var dest = FsPath.join(into, name)
        if (isRefused(dest) || isClosed(source)) return false
        val sourceEntry = files.statRich(source) ?: error("$name is not there")
        if (sourceEntry.kind == ModeBits.EntryKind.UNKNOWN) return false
        val isDirectory = sourceEntry.kind == ModeBits.EntryKind.DIRECTORY
        val existing = files.statRich(dest)

        // Canonical, since /sdcard and /storage/emulated/0 are one folder and a file copied onto itself is emptied.
        val placement = ConflictPlan.placementOf(canonical(source), canonical(dest))
        when (placement) {
            ConflictPlan.Placement.INSIDE_SOURCE -> error("cannot put $name inside itself")
            ConflictPlan.Placement.SAME -> {
                if (move) return false
                dest = freeName(into, name)
            }
            ConflictPlan.Placement.SEPARATE,
            ConflictPlan.Placement.HOLDS_SOURCE -> Unit
        }

        if (existing != null && placement != ConflictPlan.Placement.SAME) {
            val kind = ConflictPlan.classify(isDirectory, existing.kind == ModeBits.EntryKind.DIRECTORY)
            when (decide(source, dest, kind)) {
                null,
                ConflictPlan.Action.SKIP -> return false
                ConflictPlan.Action.KEEP_BOTH -> dest = freeName(into, name)
                ConflictPlan.Action.REPLACE -> {
                    check(placement != ConflictPlan.Placement.HOLDS_SOURCE) {
                        "cannot replace the folder that holds $name"
                    }
                    return replace(source, dest, isDirectory, move)
                }
                ConflictPlan.Action.MERGE -> Unit
            }
        }

        return when {
            move && existing == null && files.rename(source, dest) -> true
            isDirectory -> transferFolder(source, dest, move)
            else -> transferFile(source, dest, move)
        }
    }

    private fun Job.replace(source: String, dest: String, isDirectory: Boolean, move: Boolean): Boolean {
        if (move && swapIn(source, dest)) return true
        val skippedBefore = skipped
        val isPut =
            put(dest) { part ->
                if (isDirectory) {
                    // The source goes last and whole, so that it is all there if this one fails.
                    val _ = transferFolder(source, part, move = false)
                } else {
                    files.read(source).use { input -> files.write(part).use { pump(input, it) } }
                }
            }
        // What was left out is nowhere else.
        if (isPut && move && skipped == skippedBefore) files.delete(source, recursive = true)
        return isPut
    }

    /** What [make] makes under a hidden name takes the place of what is at [dest] once it is whole. */
    private fun Job.put(dest: String, make: (part: String) -> Unit): Boolean {
        val part = hiddenBeside(dest)
        val isPut = runCatching {
            make(part)
            if (!cancelled.get() && files.statRich(dest) != null) files.becomeLike(part, dest)
            !cancelled.get() &&
                (swapIn(part, dest) || throw IOException("could not put ${File(dest).name} in its place"))
        }
        if (isPut.getOrDefault(false)) return true
        val _ = runCatching { files.delete(part, recursive = true) }
        return isPut.getOrThrow()
    }

    /**
     * Renames [from] to [dest], in the place of what is there. False, or an exception, when both stayed as they were.
     */
    private fun Job.swapIn(from: String, dest: String): Boolean {
        val old = files.statRich(dest)
        val hasFolder = listOf(old, files.statRich(from)).any { it?.kind == ModeBits.EntryKind.DIRECTORY }
        // A file replaces a file in one step.
        if (old == null || !hasFolder) return files.rename(from, dest)

        val aside = hiddenBeside(dest)
        if (!files.rename(dest, aside)) return false
        val renamed = runCatching { files.rename(from, dest) }
        if (!renamed.getOrDefault(false)) {
            if (!runCatching { files.rename(aside, dest) }.getOrDefault(false)) {
                throw IOException(
                    "${File(dest).name} was not replaced, and is now at $aside",
                    renamed.exceptionOrNull(),
                )
            }
            return renamed.getOrThrow()
        }
        if (runCatching { files.delete(aside, recursive = true) }.isFailure) {
            throw IOException("${File(dest).name} was replaced, but the old one could not be deleted from $aside")
        }
        return true
    }

    private fun isRefused(path: String): Boolean = UserStoragePath.ofOther(path, SHELL_USER)?.isRefused == true

    private fun isClosed(path: String): Boolean = UserStoragePath.ofOther(path, SHELL_USER)?.isInClosed == true

    private fun hiddenBeside(path: String): String {
        val dot = if (UserStoragePath.ofOther(path, SHELL_USER) == null) "." else ""
        return FsPath.join(FsPath.parentOf(path) ?: "/", "${dot}kirizuku-${UUID.randomUUID()}")
    }

    private fun Job.transferFolder(source: String, dest: String, move: Boolean): Boolean {
        files.mkdir(dest)
        val listing = files.listRich(source)
        check(!listing.truncated) { "${File(source).name} holds more files than can be copied at once" }
        for (child in listing.entries) {
            if (cancelled.get()) return false
            when (child.kind) {
                ModeBits.EntryKind.DIRECTORY,
                ModeBits.EntryKind.REGULAR_FILE ->
                    if (!transfer(FsPath.join(source, child.name.display), dest, move) && !cancelled.get()) skipped++
                // Where a link leads is its owner's choice, and root reads everywhere; a pipe may never end.
                ModeBits.EntryKind.SYMLINK,
                ModeBits.EntryKind.SOCKET,
                ModeBits.EntryKind.FIFO,
                ModeBits.EntryKind.BLOCK_DEVICE,
                ModeBits.EntryKind.CHAR_DEVICE,
                ModeBits.EntryKind.UNKNOWN -> skipped++
            }
        }
        if (cancelled.get()) return false
        if (move) {
            // Fails while a skipped file is still in it, and then the folder stays.
            val _ = runCatching { files.delete(source, recursive = false) }
        }
        return true
    }

    private fun Job.transferFile(source: String, dest: String, move: Boolean): Boolean {
        val isPut =
            put(dest) { part ->
                files.read(source).use { input -> files.write(part).use { output -> pump(input, output) } }
            }
        if (isPut && move) files.delete(source, recursive = false)
        return isPut
    }

    private fun Job.pump(input: InputStream, output: OutputStream) {
        while (!cancelled.get()) {
            val read = input.read(buffer)
            if (read <= 0) return
            output.write(buffer, 0, read)
            bytesDone += read
            val now = state
            if (now is JobState.Running) state = now.copy(bytesDone = bytesDone)
        }
    }

    private fun Job.archive(request: Request.Archive) {
        check(files.statRich(request.dest) == null) { "${File(request.dest).name} already exists" }
        val entries = ArrayList<ArchiveCodec.Source>()
        request.sources.forEach { collect(it, File(it).name, entries) }
        if (cancelled.get()) return
        val whole = runCatching {
            files.write(request.dest).use { output ->
                ArchiveCodec.write(output, request.format, entries) { entry, sink ->
                    progress(changed, entries.size, entry.path)
                    if (!entry.directory) files.read(entry.file).use { pump(it, sink) }
                    if (!cancelled.get()) changed++
                    !cancelled.get()
                }
            }
        }
        if (whole.isFailure || cancelled.get()) {
            val _ = runCatching { files.delete(request.dest, recursive = false) }
            changed = 0
        }
        whole.getOrThrow()
    }

    private fun Job.collect(source: String, name: String, into: MutableList<ArchiveCodec.Source>) {
        if (cancelled.get()) return
        if (isClosed(source)) {
            skipped++
            return
        }
        val entry = files.statRich(source) ?: error("${File(source).name} is not there")
        when (entry.kind) {
            ModeBits.EntryKind.DIRECTORY -> {
                into.add(ArchiveCodec.Source("$name/", source, size = 0L, entry.modified))
                val listing = files.listRich(source)
                check(!listing.truncated) { "$name holds more files than an archive can" }
                listing.entries.forEach { child ->
                    collect(FsPath.join(source, child.name.display), "$name/${child.name.display}", into)
                }
            }
            ModeBits.EntryKind.REGULAR_FILE -> into.add(ArchiveCodec.Source(name, source, entry.size, entry.modified))
            ModeBits.EntryKind.SYMLINK,
            ModeBits.EntryKind.SOCKET,
            ModeBits.EntryKind.FIFO,
            ModeBits.EntryKind.BLOCK_DEVICE,
            ModeBits.EntryKind.CHAR_DEVICE,
            ModeBits.EntryKind.UNKNOWN -> skipped++
        }
        check(into.size <= ArchiveCodec.ARCHIVE_ENTRIES_MAX) {
            "an archive holds at most ${ArchiveCodec.ARCHIVE_ENTRIES_MAX} entries"
        }
    }

    private fun Job.extract(request: Request.Extract) {
        files.mkdir(request.into)
        files.read(request.archive).use { archive ->
            val _ =
                ArchiveCodec.extract(archive, request.format) { info, content ->
                    // An archive has no way out of its middle but an exception; what is left is only skipped over.
                    if (cancelled.get()) return@extract
                    progress(changed + skipped, 0, info.path)
                    if (extractEntry(request, info, content)) changed++ else if (!cancelled.get()) skipped++
                }
        }
    }

    private fun Job.extractEntry(
        request: Request.Extract,
        info: ArchiveCodec.ArchiveEntryInfo,
        content: InputStream,
    ): Boolean {
        if (info.kind == ArchiveCodec.ArchiveEntryInfo.Kind.OTHER) return false
        var dest = FsPath.join(request.into, info.path.trimEnd('/'))
        if (isRefused(dest)) return false
        val existing = files.statRich(dest)
        if (info.directory && existing?.opensAsDirectory == true) return true
        val parent = FsPath.parentOf(dest) ?: request.into
        if (existing != null) {
            val kind = ConflictPlan.classify(info.directory, existing.opensAsDirectory)
            when (decide("${request.archive}/${info.path}", dest, kind)) {
                null,
                ConflictPlan.Action.SKIP -> return false
                ConflictPlan.Action.KEEP_BOTH,
                ConflictPlan.Action.MERGE -> dest = freeName(parent, File(dest).name)
                ConflictPlan.Action.REPLACE -> Unit
            }
        }
        if (!files.exists(parent)) files.mkdir(parent)
        return put(dest) { part ->
            if (info.directory) files.mkdir(part) else files.write(part).use { pump(content, it) }
        }
    }

    private fun Job.freeName(folder: String, name: String): String =
        FsPath.join(folder, ConflictPlan.keepBothName(name) { files.statRich(FsPath.join(folder, it)) != null })

    private fun canonical(path: String): String = runCatching { File(path).canonicalPath }.getOrDefault(path)

    /** What to do about something in the way, or null when the job is cancelled instead. */
    private fun Job.decide(source: String, dest: String, kind: ConflictPlan.ConflictKind): ConflictPlan.Action? {
        val decision = decisionForAll ?: ask(source, dest, kind) ?: return null
        if (decision.scope == ConflictPlan.Scope.APPLY_ALL) decisionForAll = decision
        return ConflictPlan.effectiveAction(decision, kind)
    }

    private fun Job.ask(source: String, dest: String, kind: ConflictPlan.ConflictKind): ConflictPlan.Decision? {
        val before = state
        val waiter = ConflictWaiter()
        pendingConflict.set(waiter)
        state = JobState.Conflict(request.op, source, dest, kind)
        // A cancel that came just before had no waiter to release.
        if (!cancelled.get()) waiter.latch.await()
        state = before
        return waiter.decision
    }

    companion object {
        const val JOBS_MAX = 16

        /** The jobs on the phone's own files. */
        val onDevice by lazy { FileJobRunner(FilesBackend, serverNow = { Shizuku.binder }) }
    }
}
