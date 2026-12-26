package moe.shizuku.manager.ext.cap

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.files.ArchiveCodec
import moe.shizuku.manager.files.ConflictPlan
import moe.shizuku.manager.files.FileJobRunner
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.files.FsPath
import moe.shizuku.manager.toolbox.files.FileOpRunner

/** Mutating `files.write` capability separated from `files.read` so read-only browsing needs no write grant. */
class FilesWriteCapability : CapabilityProvider {
    override val capability: Capability = Capability.FILES_WRITE
    override val sliceName: String = "files_write"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("op_status", "cancel_op", "job_status", "cancel_job")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "mkdir" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                if (FilesBackend.exists(path)) return fail(alreadyThere(path))
                runBoolean { FilesBackend.mkdir(path); true }
            }
            "create_file" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                if (FilesBackend.exists(path)) return fail(alreadyThere(path))
                runBoolean { FilesBackend.createFile(path); true }
            }
            "rename" -> {
                val from = m["from"].asStrOrNull().orEmpty()
                val to = m["to"].asStrOrNull().orEmpty()
                // The system call replaces what has the new name. Only the case may differ, on storage that ignores it.
                if (!from.equals(to, ignoreCase = true) && FilesBackend.exists(to)) return fail(alreadyThere(to))
                if (runCatching { FilesBackend.rename(from, to) }.getOrDefault(false)) {
                    LuaValue.map("ok" to LuaValue.Bool(true))
                } else {
                    fail("Could not rename ${File(from).name}")
                }
            }
            "chmod" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                val mode = m["mode"].asIntOrNull() ?: return fail("missing mode")
                runBoolean { FilesBackend.chmod(path, mode); true }
            }
            "chown" -> {
                val path = m["path"].asStrOrNull().orEmpty()
                val uid = m["uid"].asIntOrNull() ?: return fail("missing uid")
                val gid = m["gid"].asIntOrNull() ?: return fail("missing gid")
                runBoolean { FilesBackend.chown(path, uid, gid); true }
            }
            "write_text" -> writeTextFile(m)
            "archive_extract" -> extractArchive(m)
            "archive_create" -> createArchive(m)
            "start_op" -> {
                val kind = m["kind"].asStrOrNull().orEmpty()
                val paths = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                val target = m["target"].asStrOrNull().orEmpty()
                LuaValue.map("op_id" to LuaValue.of(FileOpRunner.start(kind, paths, target)))
            }
            "op_status" -> {
                val opId = m["op_id"].asIntOrNull() ?: return LuaValue.map("running" to LuaValue.Bool(false))
                val status = FileOpRunner.status(opId) ?: return LuaValue.map("running" to LuaValue.Bool(false))
                LuaValue.map(
                    "running" to LuaValue.Bool(status.running),
                    "stage" to LuaValue.of(status.stage),
                    "name" to LuaValue.of(status.name),
                    "done" to LuaValue.of(status.done),
                    "total" to LuaValue.of(status.total),
                    "fraction" to (status.fraction?.let { LuaValue.of(it.toDouble()) } ?: LuaValue.Nil),
                    "outcome" to (status.outcome?.let(LuaValue::Str) ?: LuaValue.Nil),
                    "error" to (status.error?.let(LuaValue::Str) ?: LuaValue.Nil),
                )
            }
            "cancel_op" -> {
                val opId = m["op_id"].asIntOrNull() ?: return LuaValue.Bool(false)
                LuaValue.Bool(FileOpRunner.cancel(opId))
            }
            "start_job" -> {
                val op = FileJobRunner.Op.fromWire(m["op"].asStrOrNull().orEmpty()) ?: return fail("unknown job op")
                val paths = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
                val target = m["target"].asStrOrNull().orEmpty()
                LuaValue.map("ok" to LuaValue.Bool(true), "job_id" to LuaValue.of(FileJobRunner.start(op, paths, target)))
            }
            "job_status" -> {
                val jobId = m["job_id"].asIntOrNull() ?: return LuaValue.map("state" to LuaValue.of("idle"))
                encodeJobState(FileJobRunner.status(jobId))
            }
            "resolve_conflict" -> {
                val jobId = m["job_id"].asIntOrNull() ?: return fail("missing job_id")
                val action = ConflictPlan.Action.fromWire(m["action"].asStrOrNull().orEmpty()) ?: return fail("unknown action")
                val scope = ConflictPlan.Scope.fromWire(m["scope"].asStrOrNull().orEmpty())
                LuaValue.map("ok" to LuaValue.Bool(FileJobRunner.resolveConflict(jobId, ConflictPlan.Decision(action, scope))))
            }
            "cancel_job" -> {
                val jobId = m["job_id"].asIntOrNull() ?: return LuaValue.Bool(false)
                LuaValue.Bool(FileJobRunner.cancel(jobId))
            }
            else -> throw IllegalArgumentException("unknown files_write method: $method")
        }
    }

    private fun encodeJobState(state: FileJobRunner.JobState): LuaValue =
        when (state) {
            FileJobRunner.JobState.Idle -> LuaValue.map("state" to LuaValue.of("idle"))
            is FileJobRunner.JobState.Running ->
                LuaValue.map(
                    "state" to LuaValue.of("running"),
                    "op" to LuaValue.of(state.op.wire),
                    "done_count" to LuaValue.of(state.doneCount),
                    "total_count" to LuaValue.of(state.totalCount),
                    "bytes_done" to LuaValue.of(state.bytesDone),
                    "bytes_total" to LuaValue.of(state.bytesTotal),
                    "current_name" to LuaValue.of(state.currentName),
                )
            is FileJobRunner.JobState.Conflict ->
                LuaValue.map(
                    "state" to LuaValue.of("conflict"),
                    "op" to LuaValue.of(state.op.wire),
                    "source" to LuaValue.of(state.source),
                    "dest" to LuaValue.of(state.dest),
                    "kind" to LuaValue.of(state.kind.wire),
                    "can_merge" to LuaValue.Bool(state.kind.canMerge),
                )
            is FileJobRunner.JobState.Done ->
                LuaValue.map(
                    "state" to LuaValue.of("done"),
                    "op" to LuaValue.of(state.op.wire),
                    "changed_count" to LuaValue.of(state.changedCount),
                    "skipped_count" to LuaValue.of(state.skippedCount),
                )
            is FileJobRunner.JobState.Failed ->
                LuaValue.map(
                    "state" to LuaValue.of("failed"),
                    "op" to LuaValue.of(state.op.wire),
                    "message" to LuaValue.of(state.message),
                )
        }

    private fun writeTextFile(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return fail("missing path")
        val text = m["text"].asStrOrNull() ?: return fail("missing text")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > TEXT_EDITOR_BYTES_MAX) return fail("file exceeds 2 MiB editor limit")
        return runBoolean {
            FilesBackend.openWrite(path).use { pfd ->
                FileOutputStream(pfd.fileDescriptor).use { it.write(bytes) }
            }
            true
        }
    }

    private fun extractArchive(m: Map<String, LuaValue>): LuaValue {
        val path = m["path"].asStrOrNull() ?: return fail("missing path")
        val targetDir = m["target_dir"].asStrOrNull() ?: return fail("missing target_dir")
        val format = ArchiveCodec.Format.fromName(path) ?: return fail("unsupported archive")
        val buf = ByteArray(ConflictPlan.COPY_BUFFER_BYTES)
        return runCatching {
            FilesBackend.mkdir(targetDir)
            val count =
                FilesBackend.openRead(path).use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { input ->
                        ArchiveCodec.extract(input, format) { info, stream ->
                            val outPath = FsPath.join(targetDir, info.path)
                            if (info.directory) {
                                FilesBackend.mkdir(outPath)
                            } else {
                                File(outPath).parent?.let { FilesBackend.mkdir(it) }
                                FilesBackend.openWrite(outPath).use { outPfd ->
                                    FileOutputStream(outPfd.fileDescriptor).use { out ->
                                        while (true) {
                                            val n = stream.read(buf)
                                            if (n <= 0) break
                                            out.write(buf, 0, n)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            LuaValue.map("ok" to LuaValue.Bool(true), "count" to LuaValue.of(count))
        }.getOrElse { fail(it.message ?: it.javaClass.simpleName) }
    }

    private fun createArchive(m: Map<String, LuaValue>): LuaValue {
        val destPath = m["dest"].asStrOrNull() ?: return fail("missing dest")
        val formatWire = m["format"].asStrOrNull() ?: "zip"
        val format = ArchiveCodec.Format.fromWire(formatWire) ?: return fail("unsupported format")
        val sources = m["paths"].asArrayOrNull().orEmpty().mapNotNull { it.asStrOrNull() }
        if (sources.isEmpty()) return fail("no sources")
        if (FilesBackend.exists(destPath)) return fail(alreadyThere(destPath))
        return runCatching {
            val collected = ArrayList<Pair<String, ByteArray>>()
            for (src in sources) {
                val baseName = File(src).name
                collectForArchive(src, baseName, collected)
            }
            FilesBackend.openWrite(destPath).use { outPfd ->
                FileOutputStream(outPfd.fileDescriptor).use { out ->
                    when (format) {
                        ArchiveCodec.Format.ZIP, ArchiveCodec.Format.APKS, ArchiveCodec.Format.XAPK ->
                            ArchiveCodec.writeZip(out, collected)
                        ArchiveCodec.Format.TAR -> ArchiveCodec.writeTar(out, collected)
                        ArchiveCodec.Format.TAR_GZ -> ArchiveCodec.writeTarGz(out, collected)
                    }
                }
            }
            LuaValue.map("ok" to LuaValue.Bool(true), "count" to LuaValue.of(collected.size))
        }.getOrElse { fail(it.message ?: it.javaClass.simpleName) }
    }

    private fun collectForArchive(src: String, relPath: String, out: MutableList<Pair<String, ByteArray>>) {
        val st = FilesBackend.statRich(src) ?: return
        if (st.kind == moe.shizuku.manager.files.ModeBits.EntryKind.DIRECTORY) {
            val listing = FilesBackend.listRich(src)
            for (child in listing.entries) {
                collectForArchive(FsPath.join(src, child.name.display), "$relPath/${child.name.display}", out)
            }
        } else {
            FilesBackend.openRead(src).use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    out.add(relPath to input.readBytes())
                }
            }
        }
    }

    private fun runBoolean(block: () -> Boolean): LuaValue =
        runCatching(block)
            .fold(
                onSuccess = { LuaValue.map("ok" to LuaValue.Bool(it)) },
                onFailure = { fail(it.message ?: it.javaClass.simpleName) },
            )

    private fun alreadyThere(path: String): String = "${File(path).name} already exists"

    private fun fail(message: String): LuaValue =
        LuaValue.map("ok" to LuaValue.Bool(false), "error" to LuaValue.of(message))

    private companion object {
        const val TEXT_EDITOR_BYTES_MAX = 2 * 1024 * 1024
    }
}
