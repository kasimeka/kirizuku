package moe.shizuku.manager.files

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.manage.PackageTools
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.json.JSONArray
import org.json.JSONObject

/**
 * An app's Android/data and Android/obb, the parts the shell can reach (it is denied /data/user/0). Import replaces
 * only the sections the manifest names, so an archive without OBB leaves the device's OBB alone.
 */
object AppDataArchive {

    private const val FORMAT = "kirizuku-app-data"
    private val ACCEPTED_FORMATS = setOf(FORMAT, "shizuku-next-app-data")
    private const val VERSION = 1

    private const val MANIFEST = "manifest.json"
    private const val DATA = "data"
    private const val OBB = "obb"

    private const val CHUNK = 64 * 1024
    private const val MANIFEST_READ_BYTES = 4096
    private const val MAX_MANIFEST = 64 * 1024
    private const val MANIFEST_INDENT = 2
    private const val BACKUP_MARK = ".shizuku-import-"
    private const val WORKSPACE = "/data/local/tmp"

    /** [folder] is in the shared storage of the user the app runs for; `/sdcard` is always the shell's own. */
    private data class Section(val key: String, val folder: String)

    private val SECTIONS =
        listOf(
            Section(DATA, "Android/data"),
            Section(OBB, "Android/obb"),
        )
    private val KEYS = SECTIONS.map { it.key }.toSet()

    private data class Manifest(val packageName: String, val sections: List<String>)

    private class Target(val key: String, val path: String) {
        var backup: String? = null
        var touched: Boolean = false
    }

    private class Task(val onProgress: (FileOperations.Progress) -> Unit, val cancelled: () -> Boolean)

    private class ImportPaths(val id: String) {
        val staging = "$WORKSPACE/shizuku-appdata-$id.zip"
        val work = "$WORKSPACE/shizuku-appdata-$id"
    }

    sealed interface Outcome {
        data object Done : Outcome

        data class Failed(val message: String) : Outcome

        data object Cancelled : Outcome
    }

    fun fileName(packageName: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "kirizuku-$packageName-data-$stamp.zip"
    }

    /** Empty when Shizuku is not available. */
    fun availableSections(packageName: String): List<String> =
        runCatching {
                SECTIONS.filter { PrivilegedFiles.exists(pathFor(packageName, it)) }.map { it.key }
            }
            .getOrDefault(emptyList())

    /** Stops the app first, for a snapshot. A failed or cancelled export deletes the partial document. */
    @Suppress("TooGenericExceptionCaught") // Whatever stops an export is shown as its outcome.
    suspend fun export(
        context: Context,
        packageName: String,
        uri: Uri,
        onProgress: (FileOperations.Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        withContext(Dispatchers.IO) {
            var keep = false
            try {
                val result = Task(onProgress, cancelled).exportNow(context, packageName, uri)
                keep = result is Done
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome.Failed(e.message ?: "could not export app data")
            } finally {
                if (!keep) deleteDocument(context, uri)
            }
        }

    private fun Task.exportNow(context: Context, packageName: String, uri: Uri): Outcome {
        if (cancelled()) return Cancelled

        val present = SECTIONS.filter { PrivilegedFiles.exists(pathFor(packageName, it)) }
        return when {
            present.isEmpty() -> Outcome.Failed("this app has no OBB or external data")
            !PackageTools.forceStop(UserPackage.own(packageName)) -> Outcome.Failed("could not stop the app")
            else -> writeArchive(context, uri, packageName, present)
        }
    }

    private fun Task.writeArchive(context: Context, uri: Uri, packageName: String, present: List<Section>): Outcome {
        val total = present.sumOf { weigh(pathFor(packageName, it), cancelled) }
        return if (cancelled()) {
            Cancelled
        } else {
            context.contentResolver.openOutputStream(uri)?.use { raw ->
                ZipOutputStream(raw).use { zip -> writeSections(zip, packageName, present, total) }
            } ?: Outcome.Failed("could not open the chosen file")
        }
    }

    private fun Task.writeSections(
        zip: ZipOutputStream,
        packageName: String,
        present: List<Section>,
        total: Long,
    ): Outcome {
        writeManifest(zip, packageName, present.map { it.key })
        onProgress(FileOperations.Progress(COMPRESSING, "", 0, total))

        var done = 0L
        val finished = present.all { section ->
            writeSection(zip, pathFor(packageName, section), section.key, done, total)?.also { done += it } != null
        }
        return if (finished) Done else Cancelled
    }

    /** The bytes written, or null when cancelled. */
    private fun Task.writeSection(
        zip: ZipOutputStream,
        root: String,
        key: String,
        doneBefore: Long,
        total: Long,
    ): Long? {
        zip.putNextEntry(ZipEntry("$key/"))
        zip.closeEntry()

        val entries = buildList {
            collect(root, cancelled) { path, directory -> if (path != root) add(path to directory) }
        }
        if (cancelled()) return null

        var done = 0L
        val finished = entries.all { (path, directory) ->
            val entryName = "$key/${path.removePrefix(root).removePrefix("/")}"
            writeEntry(zip, entryName, path, directory)?.also { moved ->
                done += moved
                if (!directory) {
                    onProgress(
                        FileOperations.Progress(
                            COMPRESSING,
                            File(path).name,
                            doneBefore + done,
                            total,
                        )
                    )
                }
            } != null
        }
        return if (finished) done else null
    }

    private fun Task.writeEntry(zip: ZipOutputStream, entryName: String, path: String, directory: Boolean): Long? =
        when {
            cancelled() -> null
            directory -> {
                zip.putNextEntry(ZipEntry("$entryName/"))
                zip.closeEntry()
                0L
            }
            else -> {
                zip.putNextEntry(ZipEntry(entryName))
                ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(path))
                    .use { input -> FileOperations.pump(input, zip, cancelled) }
                    ?.also { zip.closeEntry() }
            }
        }

    /**
     * Unpacked and checked in the shell's directory first; existing targets are renamed aside so a failure can roll
     * back. The app is left stopped: started during the replace, a game writes over the restore.
     */
    @Suppress("TooGenericExceptionCaught") // Whatever stops an import is rolled back and shown as its outcome.
    suspend fun import(
        context: Context,
        packageName: String,
        uri: Uri,
        onProgress: (FileOperations.Progress) -> Unit,
        cancelled: () -> Boolean,
    ): Outcome =
        withContext(Dispatchers.IO) {
            val paths = ImportPaths(UUID.randomUUID().toString().replace("-", ""))
            val targets = mutableListOf<Target>()

            try {
                Task(onProgress, cancelled).importNow(context, packageName, uri, paths, targets)
            } catch (e: CancellationException) {
                val _ = rollback(targets)
                throw e
            } catch (e: Exception) {
                afterRollback(targets, Outcome.Failed(e.message ?: "could not import app data"))
            } finally {
                listOf(paths.work, paths.staging).forEach { path ->
                    val _ = runCatching { if (PrivilegedFiles.exists(path)) PrivilegedFiles.delete(path) }
                }
            }
        }

    /** [targets] is filled as soon as there are any, so a failure can put them back. */
    private suspend fun Task.importNow(
        context: Context,
        packageName: String,
        uri: Uri,
        paths: ImportPaths,
        targets: MutableList<Target>,
    ): Outcome {
        stage(context, uri, paths.staging)
        val manifest = if (cancelled()) null else readManifest(paths.staging)
        return when {
            cancelled() -> Cancelled
            manifest == null -> Outcome.Failed("that file is not a Shizuku app data archive")
            manifest.packageName != packageName -> Outcome.Failed("that archive belongs to ${manifest.packageName}")
            else ->
                unpack(manifest.sections, paths)
                    ?: stopApp(packageName)
                    ?: replace(packageName, manifest.sections, paths, targets)
        }
    }

    /** Null when the archive unpacked and holds what its manifest says. */
    private suspend fun Task.unpack(sections: List<String>, paths: ImportPaths): Outcome? =
        FileOperations.extract(paths.staging, paths.work, onProgress, cancelled).orStop {
            mismatch(sections, paths.work)
        }

    /** Null to go on, or the outcome that stops. */
    private inline fun FileOperations.Outcome.orStop(onDone: () -> Outcome?): Outcome? =
        when (this) {
            FileOperations.Outcome.Done -> onDone()
            FileOperations.Outcome.Cancelled -> Outcome.Cancelled
            is FileOperations.Outcome.Failed -> Outcome.Failed(message)
        }

    private fun mismatch(sections: List<String>, work: String): Outcome? {
        val top = PrivilegedFiles.list(work).map { it.name }.toSet()
        return if (top != (sections + MANIFEST).toSet()) {
            Outcome.Failed("the archive does not match its manifest")
        } else {
            sections
                .firstOrNull { !PrivilegedFiles.exists("$work/$it") }
                ?.let { Outcome.Failed("the archive is missing $it") }
        }
    }

    private fun stopApp(packageName: String): Outcome? =
        if (PackageTools.forceStop(UserPackage.own(packageName))) null else Outcome.Failed("could not stop the app")

    private suspend fun Task.replace(
        packageName: String,
        sections: List<String>,
        paths: ImportPaths,
        targets: MutableList<Target>,
    ): Outcome {
        sections.mapTo(targets) { key -> Target(key, targetFor(packageName, key)) }

        // Everything is moved aside before anything is copied, so a failure leaves the device as it was.
        val stopped = moveAside(targets, paths.id) ?: copyIn(targets, paths.work)
        if (stopped != null) {
            return afterRollback(targets, stopped)
        }

        targets
            .flatMap { leftBeside(it.path) }
            .forEach { old ->
                val _ = runCatching { PrivilegedFiles.delete(old) }
            }
        return Done
    }

    private fun Task.moveAside(targets: List<Target>, id: String): Outcome? = targets.firstNotNullOfOrNull { target ->
        val backup = target.path + BACKUP_MARK + id
        when {
            cancelled() -> Outcome.Cancelled
            // Not `exists`, which is false too when the service cannot be asked.
            PrivilegedFiles.statRich(target.path) == null -> null
            PrivilegedFiles.rename(target.path, backup) -> {
                target.backup = backup
                null
            }
            else -> Outcome.Failed("could not move ${target.path} aside")
        }
    }

    /** What earlier imports of [path] left beside it: the data from before one that was killed, for example. */
    private fun leftBeside(path: String): List<String> {
        val file = File(path)
        val folder = file.parent ?: return emptyList()
        return runCatching { PrivilegedFiles.list(folder) }
            .getOrDefault(emptyList())
            .filter { it.name.startsWith(file.name + BACKUP_MARK) }
            .map { FileOperations.join(folder, it.name) }
    }

    private suspend fun Task.copyIn(targets: List<Target>, work: String): Outcome? =
        targets.firstNotNullOfOrNull { target ->
            if (cancelled()) Outcome.Cancelled else copyInto(target, work)
        }

    private suspend fun Task.copyInto(target: Target, work: String): Outcome? {
        val source = "$work/${target.key}"
        if (!PrivilegedFiles.exists(target.path)) {
            PrivilegedFiles.mkdir(target.path)
            target.touched = true
        }
        val children = PrivilegedFiles.list(source).map { "$source/${it.name}" }
        return FileOperations.copy(children, target.path, onProgress, cancelled).orStop { null }
    }

    private fun stage(context: Context, uri: Uri, target: String) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("could not open the chosen file")
        input.use { source ->
            ParcelFileDescriptor.AutoCloseOutputStream(PrivilegedFiles.openWrite(target)).use { sink ->
                source.copyTo(sink, CHUNK)
            }
        }
    }

    /** Null when there is no manifest, two, or anything outside the sections. */
    private fun readManifest(path: String): Manifest? =
        ZipInputStream(ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(path))).use { zip ->
            var manifest: Manifest? = null
            val valid =
                generateSequence { zip.nextEntry }
                    .all { entry ->
                        if (entry.name == MANIFEST) {
                            manifest == null && readLimited(zip)?.let(::parseManifest)?.also { manifest = it } != null
                        } else {
                            entry.name.startsWith("$DATA/") || entry.name.startsWith("$OBB/")
                        }
                    }
            if (valid) manifest else null
        }

    private fun parseManifest(text: String): Manifest? =
        runCatching {
                val root = JSONObject(text)
                if (root.optString("format") !in ACCEPTED_FORMATS) return null
                if (root.optInt("version", -1) != VERSION) return null
                val packageName = root.optString("package")
                if (packageName.isBlank()) return null

                val array = root.optJSONArray("sections") ?: return null
                val sections = (0 until array.length()).map { array.optString(it) }
                if (sections.isEmpty() || sections.any { it !in KEYS } || sections.distinct().size != sections.size) {
                    return null
                }
                Manifest(packageName, sections)
            }
            .getOrNull()

    private fun readLimited(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(MANIFEST_READ_BYTES)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            if (output.size() + read > MAX_MANIFEST) return null
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun writeManifest(zip: ZipOutputStream, packageName: String, sections: List<String>) {
        val manifest =
            JSONObject()
                .put("format", FORMAT)
                .put("version", VERSION)
                .put("package", packageName)
                .put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
                .put("sections", JSONArray(sections))
        zip.putNextEntry(ZipEntry(MANIFEST))
        zip.write(manifest.toString(MANIFEST_INDENT).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun collect(path: String, cancelled: () -> Boolean, onEach: (String, Boolean) -> Unit) {
        val entry = entryOf(path) ?: throw IOException("$path is no longer there")
        collect(path, entry, cancelled, onEach)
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

        for (child in PrivilegedFiles.list(path)) {
            if (cancelled()) return
            collect(FileOperations.join(path, child.name), child, cancelled, onEach)
        }
    }

    private fun weigh(path: String, cancelled: () -> Boolean): Long {
        val entry = entryOf(path) ?: throw IOException("$path is no longer there")
        return weigh(path, entry, cancelled)
    }

    private fun weigh(path: String, entry: PrivilegedFiles.Entry, cancelled: () -> Boolean): Long {
        if (cancelled()) return 0
        return if (entry.directory) {
            PrivilegedFiles.list(path)
                .asSequence()
                .takeWhile { !cancelled() }
                .sumOf { weigh(FileOperations.join(path, it.name), it, cancelled) }
        } else {
            entry.size
        }
    }

    private fun entryOf(path: String): PrivilegedFiles.Entry? =
        runCatching {
                PrivilegedFiles.list(File(path).parent ?: "/").firstOrNull { it.name == File(path).name }
            }
            .getOrNull()

    /** Where the data from before still is when it could not be put back. */
    private fun rollback(targets: List<Target>): List<String> =
        targets.asReversed().mapNotNull { target ->
            val backup = target.backup
            if (backup != null || target.touched) {
                val _ = runCatching { PrivilegedFiles.delete(target.path) }
            }
            backup?.takeUnless { runCatching { PrivilegedFiles.rename(it, target.path) }.getOrDefault(false) }
        }

    private fun afterRollback(targets: List<Target>, stopped: Outcome): Outcome {
        val stranded = (rollback(targets) + targets.flatMap { leftBeside(it.path) }).distinct()
        if (stranded.isEmpty()) return stopped
        val reason = (stopped as? Outcome.Failed)?.message ?: "cancelled"
        return Outcome.Failed("$reason; data from before is kept at ${stranded.joinToString()}")
    }

    private fun deleteDocument(context: Context, uri: Uri) {
        val _ = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        val _ = runCatching { context.contentResolver.delete(uri, null, null) }
    }

    private fun pathFor(packageName: String, section: Section): String {
        require(packageName.isNotBlank() && !packageName.contains('/') && !packageName.contains('\\')) {
            "invalid package name"
        }
        return "/storage/emulated/${UserId.self().value}/${section.folder}/$packageName"
    }

    private fun targetFor(packageName: String, key: String): String {
        val section = SECTIONS.first { it.key == key }
        return pathFor(packageName, section)
    }
}
