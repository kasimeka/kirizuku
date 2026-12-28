package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Runs here over the service's descriptors, not in the service, so progress and cancel are possible. Every operation
 * stops at the first failure and names it.
 */
object FileOperations {

    private const val CHUNK_BYTES = 64 * 1024

    enum class Stage {
        COPYING,
        MOVING,
        DELETING,
        COMPRESSING,
        EXTRACTING,
    }

    /** In bytes where bytes move, in files where not. */
    data class Progress(
        val stage: Stage,
        val name: String,
        val done: Long,
        val total: Long,
    ) {
        /** Null where the total is unknown. */
        val fraction: Float?
            get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    sealed interface Outcome {
        data object Done : Outcome

        data object Cancelled : Outcome

        data class Failed(val message: String) : Outcome
    }

    suspend fun copy(
        paths: List<String>,
        into: String,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        run("copy") {
            val jobs = plan(paths, into)
            val transfer = Transfer(COPYING, jobs.sumOf { (from, _) -> weigh(from, cancelled) }, onProgress, cancelled)
            var moved = 0L
            for ((from, to) in jobs) {
                if (cancelled()) return@run Cancelled
                moved += transfer.copy(from, to, moved) ?: return@run Cancelled
            }
            Done
        }

    suspend fun move(
        paths: List<String>,
        into: String,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        run("move") {
            val jobs = plan(paths, into)
            val total = jobs.sumOf { (from, _) -> weigh(from, cancelled) }
            val transfer = Transfer(MOVING, total, onProgress, cancelled)
            var moved = 0L

            for ((from, to) in jobs) {
                if (cancelled()) return@run Cancelled
                val renamed = runCatching { PrivilegedFiles.rename(from, to) }.getOrDefault(false)
                if (renamed) {
                    moved += weigh(from, cancelled)
                    onProgress(Progress(MOVING, name(to), moved, total))
                    continue
                }
                // Copy, then delete the source only afterwards.
                moved += transfer.copy(from, to, moved) ?: return@run Cancelled
                if (!runCatching { PrivilegedFiles.delete(from) }.isSuccess) {
                    return@run Outcome.Failed("copied, but could not remove $from")
                }
            }
            Done
        }

    suspend fun remove(paths: List<String>, onProgress: (Progress) -> Unit): Outcome =
        run("remove") {
            paths.forEachIndexed { index, path ->
                onProgress(Progress(DELETING, name(path), index.toLong(), paths.size.toLong()))
                if (!runCatching { PrivilegedFiles.delete(path) }.isSuccess) {
                    return@run Outcome.Failed("could not remove ${name(path)}")
                }
            }
            Done
        }

    /** Names relative to each source's parent, so a folder unpacks as a folder. */
    suspend fun compress(
        paths: List<String>,
        target: String,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        run("compress") {
            val total = paths.sumOf { weigh(it, cancelled) }

            ZipOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(target))).use { zip ->
                val entries = paths.flatMap { zipSources(it, cancelled) }
                if (cancelled()) Outcome.Cancelled else writeEntries(zip, entries, total, onProgress, cancelled)
            }
        }

    suspend fun extract(
        archive: String,
        into: String,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        run("extract") {
            if (!PrivilegedFiles.exists(into)) PrivilegedFiles.mkdir(into)

            PrivilegedFiles.openRead(archive).use { descriptor ->
                ZipInputStream(ParcelFileDescriptor.AutoCloseInputStream(descriptor)).use { zip ->
                    unzip(zip, into, onProgress, cancelled)
                }
            }
        }

    private fun plan(paths: List<String>, into: String): List<Pair<String, String>> {
        val taken = HashSet<String>()
        return paths.map { from ->
            val wanted = join(into, name(from))
            var candidate = wanted
            var counter = 1
            while (candidate in taken || PrivilegedFiles.exists(candidate)) {
                candidate = "$wanted ($counter)"
                counter++
            }
            taken.add(candidate)
            from to candidate
        }
    }

    private class Transfer(
        val stage: Stage,
        val total: Long,
        val onProgress: (Progress) -> Unit,
        val cancelled: () -> Boolean,
    )

    /** Bytes moved, or null when cancelled. */
    private fun Transfer.copy(from: String, to: String, alreadyMoved: Long): Long? {
        val entry = entryOf(from) ?: return if (cancelled()) null else fail(from)
        return copy(from, entry, to, alreadyMoved)
    }

    private fun Transfer.copy(from: String, entry: PrivilegedFiles.Entry, to: String, alreadyMoved: Long): Long? =
        if (entry.directory) copyDirectory(from, to, alreadyMoved) else copyFile(from, to, alreadyMoved)

    private fun Transfer.copyFile(from: String, to: String, alreadyMoved: Long): Long? =
        ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(from))
            .use { input ->
                ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(to)).use { output ->
                    pump(input, output, cancelled)
                }
            }
            ?.also { moved -> onProgress(Progress(stage, name(from), alreadyMoved + moved, total)) }

    private fun Transfer.copyDirectory(from: String, to: String, alreadyMoved: Long): Long? {
        if (!PrivilegedFiles.exists(to) && runCatching { PrivilegedFiles.mkdir(to) }.isFailure) fail(from)

        var moved = 0L
        val finished =
            PrivilegedFiles.list(from).all { child ->
                !cancelled() &&
                    copy(join(from, child.name), child, join(to, child.name), alreadyMoved + moved)?.also {
                        moved += it
                    } != null
            }
        return if (finished) moved else null
    }

    private class ZipSource(val path: String, val name: String, val directory: Boolean)

    private fun zipSources(source: String, cancelled: () -> Boolean): List<ZipSource> {
        val root = File(source).parent.orEmpty()
        return buildList {
                collect(source, cancelled) { path, directory ->
                    add(ZipSource(path, path.removePrefix(root).removePrefix("/"), directory))
                }
            }
            .filter { it.name.isNotEmpty() }
    }

    private fun writeEntries(
        zip: ZipOutputStream,
        entries: List<ZipSource>,
        total: Long,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome {
        var written = 0L
        val finished = entries.all { entry ->
            val bytes = writeEntry(zip, entry, cancelled)
            if (bytes != null) {
                written += bytes
                if (!entry.directory) onProgress(Progress(COMPRESSING, name(entry.path), written, total))
            }
            bytes != null
        }
        return if (finished) Done else Cancelled
    }

    private fun writeEntry(zip: ZipOutputStream, entry: ZipSource, cancelled: () -> Boolean): Long? =
        when {
            cancelled() -> null
            entry.directory -> {
                zip.putNextEntry(ZipEntry("${entry.name}/"))
                zip.closeEntry()
                0L
            }
            else -> {
                zip.putNextEntry(ZipEntry(entry.name))
                ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(entry.path))
                    .use { input -> pump(input, zip, cancelled) }
                    ?.also { zip.closeEntry() }
            }
        }

    private fun unzip(
        zip: ZipInputStream,
        into: String,
        onProgress: (Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome {
        var done = 0L
        val stopped =
            generateSequence { if (cancelled()) null else zip.nextEntry }
                .firstNotNullOfOrNull { entry ->
                    // Zip-slip: an entry may name `../../etc/passwd`.
                    val target = join(into, entry.name)
                    if (!isInside(into, target)) {
                        return@firstNotNullOfOrNull Outcome.Failed("${entry.name} points outside ${name(into)}")
                    }

                    done +=
                        unzipEntry(zip, entry.isDirectory, target, cancelled)
                            ?: return@firstNotNullOfOrNull Outcome.Cancelled
                    zip.closeEntry()
                    onProgress(Progress(EXTRACTING, name(entry.name), done, entry.size.coerceAtLeast(0)))
                    null
                }
        return stopped ?: if (cancelled()) Cancelled else Done
    }

    private fun unzipEntry(zip: ZipInputStream, directory: Boolean, target: String, cancelled: () -> Boolean): Long? =
        if (directory) {
            val _ = runCatching { PrivilegedFiles.mkdir(target) }
            0L
        } else {
            ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(target)).use { out ->
                pump(zip, out, cancelled)
            }
        }

    private fun entryOf(path: String): PrivilegedFiles.Entry? =
        runCatching {
                PrivilegedFiles.list(File(path).parent ?: "/").firstOrNull { it.name == name(path) }
            }
            .getOrNull()

    private fun fail(path: String): Nothing = throw IOException("$path is no longer there")

    private fun weigh(path: String, cancelled: () -> Boolean): Long {
        val entry = entryOf(path) ?: return 0
        return weigh(path, entry, cancelled)
    }

    private fun weigh(path: String, entry: PrivilegedFiles.Entry, cancelled: () -> Boolean): Long {
        if (cancelled()) return 0
        return if (entry.directory) {
            runCatching {
                    PrivilegedFiles.list(path).sumOf { child -> weigh(join(path, child.name), child, cancelled) }
                }
                .getOrDefault(0)
        } else {
            entry.size
        }
    }

    private fun collect(path: String, cancelled: () -> Boolean, onEach: (String, Boolean) -> Unit) {
        collect(path, entryOf(path) ?: fail(path), cancelled, onEach)
    }

    private fun collect(
        path: String,
        entry: PrivilegedFiles.Entry,
        cancelled: () -> Boolean,
        onEach: (String, Boolean) -> Unit,
    ) {
        if (cancelled()) return
        onEach(path, entry.directory)
        if (!entry.directory) return

        PrivilegedFiles.list(path).forEach { child ->
            if (cancelled()) return
            collect(join(path, child.name), child, cancelled, onEach)
        }
    }

    @Suppress("TooGenericExceptionCaught") // Whatever stops a file operation is shown as its outcome.
    private inline fun run(what: String, block: () -> Outcome): Outcome =
        try {
            block()
        } catch (e: Exception) {
            Outcome.Failed(e.message ?: "could not $what")
        }

    internal fun pump(input: InputStream, output: OutputStream, cancelled: () -> Boolean): Long? {
        val buffer = ByteArray(CHUNK_BYTES)
        var moved = 0L
        while (true) {
            if (cancelled()) return null
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            moved += read
        }
        // A zip is finished by its own close, not this stream's.
        output.flush()
        return moved
    }

    private fun isInside(into: String, target: String): Boolean {
        val parent = File(into).canonicalPathOrNull() ?: return false
        val child = File(target).canonicalPathOrNull() ?: return false
        return child == parent || child.startsWith("$parent/")
    }

    private fun File.canonicalPathOrNull(): String? = runCatching { canonicalPath }.getOrNull()

    private fun name(path: String): String = path.substringAfterLast('/')

    internal fun join(parent: String, child: String): String =
        if (parent.endsWith("/")) parent + child else "$parent/$child"
}
