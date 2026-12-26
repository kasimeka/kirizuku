package moe.shizuku.manager.files

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Cancellable background file job runner with an explicit `JobState` sum type,
 * reusable 64 KiB copy buffer, and conflict pause/resume.
 */
object FileJobRunner {
    const val JOB_QUEUE_MAX = 16
    const val COPY_BUFFER_BYTES = ConflictPlan.COPY_BUFFER_BYTES

    enum class Op(val wire: String) {
        COPY("copy"),
        MOVE("move"),
        DELETE("delete"),
        ;

        companion object {
            fun fromWire(value: String): Op? = entries.firstOrNull { it.wire == value }
        }
    }

    sealed interface JobState {
        data object Idle : JobState

        data class Running(
            val op: Op,
            val doneCount: Int,
            val totalCount: Int,
            val bytesDone: Long,
            val bytesTotal: Long,
            val currentName: String,
        ) : JobState

        data class Conflict(
            val op: Op,
            val source: String,
            val dest: String,
            val kind: ConflictPlan.ConflictKind,
        ) : JobState

        data class Done(
            val op: Op,
            val changedCount: Int,
            val skippedCount: Int,
        ) : JobState

        data class Failed(
            val op: Op,
            val message: String,
        ) : JobState
    }

    private class ActiveJob(
        val id: Int,
        val op: Op,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val state: AtomicReference<JobState> = AtomicReference(JobState.Idle),
        val pendingConflict: AtomicReference<ConflictWaiter?> = AtomicReference(null),
    )

    private class ConflictWaiter(
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var decision: ConflictPlan.Decision? = null,
    )

    private val nextId = AtomicInteger(1)
    private val jobs = ConcurrentHashMap<Int, ActiveJob>()

    fun start(op: Op, sources: List<String>, targetDir: String): Int {
        pruneFinished()
        val id = nextId.getAndIncrement()
        val job = ActiveJob(id = id, op = op)
        job.state.set(
            JobState.Running(
                op = op,
                doneCount = 0,
                totalCount = sources.size,
                bytesDone = 0L,
                bytesTotal = 0L,
                currentName = sources.firstOrNull()?.let { File(it).name }.orEmpty(),
            )
        )
        jobs[id] = job
        thread(name = "kiri-file-job-$id", isDaemon = true) {
            runJob(job, sources, targetDir)
        }
        return id
    }

    fun status(id: Int): JobState = jobs[id]?.state?.get() ?: JobState.Idle

    fun resolveConflict(id: Int, decision: ConflictPlan.Decision): Boolean {
        val job = jobs[id] ?: return false
        val waiter = job.pendingConflict.getAndSet(null) ?: return false
        waiter.decision = decision
        waiter.latch.countDown()
        return true
    }

    fun cancel(id: Int): Boolean {
        val job = jobs[id] ?: return false
        job.cancelled.set(true)
        job.pendingConflict.getAndSet(null)?.let { waiter ->
            waiter.decision = ConflictPlan.Decision(ConflictPlan.Action.SKIP, ConflictPlan.Scope.APPLY_ALL)
            waiter.latch.countDown()
        }
        return true
    }

    private fun pruneFinished() {
        if (jobs.size < JOB_QUEUE_MAX) return
        val finishedKeys =
            jobs.entries
                .filter { (_, job) ->
                    val st = job.state.get()
                    st is JobState.Done || st is JobState.Failed
                }
                .map { it.key }
        for (k in finishedKeys) {
            jobs.remove(k)
        }
    }

    private fun runJob(job: ActiveJob, sources: List<String>, targetDir: String) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var changed = 0
        var skipped = 0
        var applyAll: ConflictPlan.Decision? = null
        val total = sources.size
        var bytesDone = 0L

        val result = runCatching {
            for ((idx, src) in sources.withIndex()) {
                if (job.cancelled.get()) {
                    job.state.set(JobState.Done(job.op, changed, skipped))
                    return
                }
                val name = File(src).name
                job.state.set(JobState.Running(job.op, idx, total, bytesDone, 0L, name))
                when (job.op) {
                    Op.DELETE -> {
                        FilesBackend.delete(src, recursive = true)
                        changed++
                    }
                    Op.COPY, Op.MOVE -> {
                        val outcome =
                            copyOrMoveEntry(
                                job = job,
                                src = src,
                                destDir = targetDir,
                                name = name,
                                move = job.op == Op.MOVE,
                                buffer = buffer,
                                applyAllRef = { applyAll },
                                setApplyAll = { applyAll = it },
                                onBytes = { delta ->
                                    bytesDone += delta
                                    job.state.set(JobState.Running(job.op, idx, total, bytesDone, 0L, name))
                                },
                            )
                        if (outcome) changed++ else skipped++
                    }
                }
            }
            job.state.set(JobState.Done(job.op, changed, skipped))
        }
        result.onFailure { err ->
            job.state.set(JobState.Failed(job.op, err.message ?: err.javaClass.simpleName))
        }
    }

    private fun copyOrMoveEntry(
        job: ActiveJob,
        src: String,
        destDir: String,
        name: String,
        move: Boolean,
        buffer: ByteArray,
        applyAllRef: () -> ConflictPlan.Decision?,
        setApplyAll: (ConflictPlan.Decision) -> Unit,
        onBytes: (Long) -> Unit,
    ): Boolean {
        if (job.cancelled.get()) return false
        var destPath = FsPath.join(destDir, name)
        val srcStat = FilesBackend.statRich(src) ?: return false
        val srcIsDir = srcStat.kind == ModeBits.EntryKind.DIRECTORY
        val existingDest = FilesBackend.statRich(destPath)

        // Canonical, since /sdcard and /storage/emulated/0 are one folder and a file copied onto itself is emptied.
        val placement = ConflictPlan.placementOf(canonical(src), canonical(destPath))
        when (placement) {
            INSIDE_SOURCE -> error("cannot put $name inside itself")
            SAME -> {
                if (move) return false
                val copyName = ConflictPlan.keepBothName(name) { FilesBackend.exists(FsPath.join(destDir, it)) }
                destPath = FsPath.join(destDir, copyName)
            }
            SEPARATE,
            HOLDS_SOURCE -> Unit
        }

        if (existingDest != null && placement != SAME) {
            val destIsDir = existingDest.kind == ModeBits.EntryKind.DIRECTORY
            val kind = ConflictPlan.classify(srcIsDir, destIsDir)
            val decision = applyAllRef() ?: awaitConflict(job, src, destPath, kind)
            if (decision.scope == ConflictPlan.Scope.APPLY_ALL) {
                setApplyAll(decision)
            }
            when (ConflictPlan.effectiveAction(decision, kind)) {
                ConflictPlan.Action.SKIP -> return false
                ConflictPlan.Action.KEEP_BOTH -> {
                    val newName = ConflictPlan.keepBothName(name) { FilesBackend.exists(FsPath.join(destDir, it)) }
                    destPath = FsPath.join(destDir, newName)
                }
                ConflictPlan.Action.REPLACE -> {
                    check(placement != HOLDS_SOURCE) { "cannot replace the folder that holds $name" }
                    FilesBackend.delete(destPath, recursive = true)
                }
                ConflictPlan.Action.MERGE -> Unit
            }
        }

        if (move && existingDest == null && FilesBackend.rename(src, destPath)) {
            return true
        }

        if (srcIsDir) {
            FilesBackend.mkdir(destPath)
            val listing = FilesBackend.listRich(src)
            check(!listing.truncated) { "$name holds more files than can be copied at once" }
            for (child in listing.entries) {
                if (job.cancelled.get()) return false
                val childSrc = FsPath.join(src, child.name.display)
                copyOrMoveEntry(job, childSrc, destPath, child.name.display, move, buffer, applyAllRef, setApplyAll, onBytes)
            }
            if (move && !job.cancelled.get()) {
                val _ = runCatching { FilesBackend.delete(src, recursive = false) }
            }
            return true
        }

        FilesBackend.openRead(src).use { readPfd ->
            FilesBackend.openWrite(destPath).use { writePfd ->
                FileInputStream(readPfd.fileDescriptor).use { input ->
                    FileOutputStream(writePfd.fileDescriptor).use { output ->
                        while (!job.cancelled.get()) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            onBytes(read.toLong())
                        }
                    }
                }
            }
        }
        if (move && !job.cancelled.get()) {
            FilesBackend.delete(src, recursive = false)
        }
        return !job.cancelled.get()
    }

    private fun canonical(path: String): String = runCatching { File(path).canonicalPath }.getOrDefault(path)

    private fun awaitConflict(
        job: ActiveJob,
        src: String,
        dest: String,
        kind: ConflictPlan.ConflictKind,
    ): ConflictPlan.Decision {
        val waiter = ConflictWaiter()
        job.pendingConflict.set(waiter)
        job.state.set(JobState.Conflict(job.op, src, dest, kind))
        waiter.latch.await()
        return waiter.decision ?: ConflictPlan.Decision(ConflictPlan.Action.SKIP, ConflictPlan.Scope.THIS_ITEM)
    }
}
