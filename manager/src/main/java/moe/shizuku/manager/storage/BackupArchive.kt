package moe.shizuku.manager.storage

import android.annotation.SuppressLint
import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONException
import org.json.JSONObject

/** Where the app's own storage is; folders in tests. */
interface AppFiles {
    fun preferences(name: String, area: Area): SharedPreferences

    fun root(area: Area): File
}

/** A backup that was read whole and found to be in order. [folder] holds its files until [discard]. */
class ReadBackup
internal constructor(
    internal val preferences: Map<StoredPreferences, Map<String, PreferenceValue>>,
    internal val files: Set<StoredFiles>,
    internal val values: Map<StoredValue, ByteArray>,
    internal val folder: File,
) {
    /** The items in it, by name. */
    val names: Set<String>
        get() = (preferences.keys + files + values.keys).mapTo(sortedSetOf()) { it.name }

    fun discard() {
        folder.deleteRecursively()
    }
}

sealed interface ReadOutcome {
    data class Ok(val backup: ReadBackup) : ReadOutcome

    data class Refused(val why: Refusal) : ReadOutcome
}

enum class Refusal {
    NOT_A_BACKUP,
    /** Of an app newer than this one. */
    TOO_NEW,
    DAMAGED,
    TOO_LARGE,
}

/** What became of each item of a restored backup. */
data class Receipt(val restored: Set<String>, val failed: Set<String>)

/**
 * The app's storage as one zip: an index, a JSON file for each preferences file, and the files as they are.
 *
 * An archive is read whole before anything is changed, and each item is then replaced as one.
 */
class BackupArchive(
    private val items: List<StoredItem>,
    private val app: AppFiles,
    private val unpackedBytesMax: Long = UNPACKED_BYTES_MAX,
    private val wholeBytesMax: Int = WHOLE_BYTES_MAX,
) {
    init {
        require(items.map { it::class to it.name }.toSet().size == items.size) { "two stored items have one name" }
    }

    /** Fails rather than make a backup that [read] would refuse. */
    @Throws(IOException::class)
    fun write(out: OutputStream, destination: Destination, appVersion: String) {
        val files =
            items
                .filterIsInstance<StoredFiles>()
                .filter { it.keeping in destination.carries }
                .flatMap { contents(root(it)) }
        val wholes = items.mapNotNull { item -> whole(item, destination)?.let { item to it } }
        val tooLarge =
            files.sumOf(File::length) > unpackedBytesMax ||
                files.size + items.size + 2 > ENTRIES_MAX ||
                wholes.any { (_, bytes) -> bytes.size > wholeBytesMax }
        if (tooLarge) throw IOException("too much for a backup: ${files.size} files")
        ZipOutputStream(out).use { zip ->
            zip.entry(INDEX) {
                val index = JSONObject().put(FORMAT, FORMAT_NAME).put(VERSION, CURRENT).put(APP_VERSION, appVersion)
                write(index.toString(2).encodeToByteArray())
            }
            wholes.forEach { (item, bytes) -> zip.entry(item.path()) { write(bytes) } }
            items.filterIsInstance<StoredFiles>().filter { it.keeping in destination.carries }.forEach { zip.files(it) }
            zip.entry(END) {}
        }
    }

    /** The names of the items that [write] would write something of now. */
    fun carried(destination: Destination): Set<String> =
        items
            .filter {
                when (it) {
                    is StoredPreferences ->
                        app.preferences(it.name, it.area).all.keys.any { key -> it.keeping(key) in destination.carries }
                    is StoredFiles -> it.keeping in destination.carries
                    is StoredValue -> it.keeping in destination.carries && it.read() != null
                }
            }
            .mapTo(sortedSetOf(), StoredItem::name)

    /** What [read] takes into memory whole; null for what it does not, or when there is nothing to write. */
    private fun whole(item: StoredItem, destination: Destination): ByteArray? =
        when (item) {
            is StoredPreferences -> item.json(destination).encodeToByteArray()
            is StoredFiles -> null
            is StoredValue -> if (item.keeping in destination.carries) item.read() else null
        }

    private fun StoredPreferences.json(destination: Destination): String {
        val json = JSONObject()
        app.preferences(name, area).all.forEach { (key, raw) ->
            if (keeping(key) in destination.carries) preferenceValueOf(raw)?.let { json.put(key, it.toJson()) }
        }
        return json.toString(2)
    }

    private fun ZipOutputStream.files(item: StoredFiles) {
        // The folder itself, so that an empty one is told from one that the backup does not have.
        entry("${item.path()}/") {}
        val root = root(item)
        contents(root).forEach { file ->
            val path = if (file == root) SELF else file.toRelativeString(root)
            entry("${item.path()}/$path") { file.inputStream().use { it.copyTo(this) } }
        }
    }

    private fun root(item: StoredFiles) = File(app.root(item.area), item.name)

    private fun contents(root: File): Sequence<File> =
        root
            .walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it.isFile && !it.name.startsWith(".") }

    /** Unpacks into [staging]. What goes to the shared storage is copied from there, and the rest is moved. */
    fun read(input: InputStream, from: Destination, staging: File): ReadOutcome {
        staging.deleteRecursively()
        val outcome =
            try {
                unpack(input, staging)?.let(ReadOutcome::Refused) ?: understand(staging, from)
            } catch (_: IOException) {
                ReadOutcome.Refused(Refusal.DAMAGED)
            } catch (_: JSONException) {
                ReadOutcome.Refused(Refusal.DAMAGED)
            }
        if (outcome is ReadOutcome.Refused) staging.deleteRecursively()
        return outcome
    }

    private fun unpack(input: InputStream, staging: File): Refusal? {
        if (!staging.mkdirs()) throw IOException("no room to unpack into")
        val root = staging.canonicalFile
        var left = unpackedBytesMax
        var entries = 0
        ZipInputStream(input).use { zip ->
            generateSequence { zip.nextEntry }
                .forEach { entry ->
                    if (++entries > ENTRIES_MAX) return Refusal.TOO_LARGE
                    val target = File(root, entry.name).canonicalFile
                    if (!target.startsWith(root) || target == root) return Refusal.DAMAGED
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        left -= zip.copyBounded(target, left) ?: return Refusal.TOO_LARGE
                    }
                }
            // The zip's own index follows the last entry, and whoever writes it into a pipe fails when nobody reads it.
            val rest = ByteArray(DEFAULT_BUFFER_SIZE)
            generateSequence { input.read(rest).takeIf { it >= 0 } }.forEach { _ -> }
        }
        return if (entries == 0) Refusal.NOT_A_BACKUP else null
    }

    private fun understand(staging: File, from: Destination): ReadOutcome {
        val wholes = items.filter { it !is StoredFiles }.map { it.path() } + INDEX
        if (wholes.any { File(staging, it).length() > wholeBytesMax }) return ReadOutcome.Refused(Refusal.TOO_LARGE)
        val index = File(staging, INDEX).takeIf(File::isFile)?.let { JSONObject(it.readText()) }
        if (index?.optString(FORMAT) != FORMAT_NAME) return ReadOutcome.Refused(Refusal.NOT_A_BACKUP)
        if (index.getInt(VERSION) > CURRENT) return ReadOutcome.Refused(Refusal.TOO_NEW)
        if (!File(staging, END).isFile) return ReadOutcome.Refused(Refusal.DAMAGED)

        val preferences =
            items.filterIsInstance<StoredPreferences>().mapNotNull { item ->
                val file = File(staging, item.path()).takeIf(File::isFile) ?: return@mapNotNull null
                val json = JSONObject(file.readText())
                val values =
                    json.keys().asSequence().associateWith { key ->
                        preferenceValueOf(json.getJSONObject(key)) ?: throw JSONException("no value for $key")
                    }
                item to values.filterKeys { item.keeping(it) in from.carries }
            }
        val files =
            items.filterIsInstance<StoredFiles>().filter {
                it.keeping in from.carries && File(staging, it.path()).isDirectory
            }
        val values =
            items.filterIsInstance<StoredValue>().mapNotNull { item ->
                File(staging, item.path())
                    .takeIf { it.isFile && item.keeping in from.carries }
                    ?.let { item to it.readBytes() }
            }
        return ReadOutcome.Ok(ReadBackup(preferences.toMap(), files.toSet(), values.toMap(), staging))
    }

    /** Leaves alone what the backup does not have, and in the rest what a backup never has. */
    fun restore(backup: ReadBackup): Receipt {
        val results =
            backup.preferences.map { (item, values) -> item.name to replace(item, values) } +
                backup.files.map { it.name to replace(it, File(backup.folder, it.path())) } +
                backup.values.map { (item, bytes) -> item.name to item.write(bytes) }
        backup.discard()
        val (restored, failed) = results.partition { (_, ok) -> ok }
        return Receipt(restored.mapTo(sortedSetOf()) { it.first }, failed.mapTo(sortedSetOf()) { it.first })
    }

    @SuppressLint("UseKtx")
    private fun replace(item: StoredPreferences, values: Map<String, PreferenceValue>): Boolean {
        val preferences = app.preferences(item.name, item.area)
        val editor = preferences.edit()
        preferences.all.keys.filter { item.keeping(it) == Keeping.KEPT }.forEach(editor::remove)
        values.forEach { (key, value) -> editor.put(key, value) }
        // The KTX `edit` drops the answer, which the receipt needs.
        return editor.commit()
    }

    private fun replace(item: StoredFiles, unpacked: File): Boolean {
        val target = root(item)
        val old = File(target.parentFile, ".old-${target.name}")
        // A process that died between the two renames below left only this one.
        if (target.exists()) old.deleteRecursively() else old.renameTo(target)
        val next = File(target.parentFile, ".next-${target.name}")
        next.deleteRecursively()
        val unpackedItem = File(unpacked, SELF).takeIf(File::isFile) ?: unpacked
        // Whole and beside the target first, as a copy to another file system can end halfway.
        val hasArrived = unpackedItem.renameTo(next) || copy(unpackedItem, next)
        val isFree = hasArrived && (!target.exists() || target.renameTo(old))
        val isReplaced = isFree && next.renameTo(target)
        if (isReplaced) {
            old.deleteRecursively()
        } else {
            next.deleteRecursively()
            if (isFree) old.renameTo(target)
        }
        return isReplaced
    }

    private fun copy(from: File, to: File): Boolean =
        try {
            from.copyRecursively(to)
        } catch (_: IOException) {
            false
        }

    private fun StoredItem.path(): String =
        when (this) {
            is StoredPreferences -> "preferences/$name.json"
            is StoredFiles -> "files/$name"
            is StoredValue -> "values/$name"
        }

    private inline fun ZipOutputStream.entry(path: String, write: ZipOutputStream.() -> Unit) {
        putNextEntry(ZipEntry(path))
        write()
        closeEntry()
    }

    /** How many bytes were written, or null when there are more than [max]. */
    private fun InputStream.copyBounded(target: File, max: Long): Long? {
        var total = 0L
        target.outputStream().use { out ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = read(buffer)
                if (read < 0) return total
                total += read
                if (total > max) return null
                out.write(buffer, 0, read)
            }
        }
    }

    companion object {
        private const val INDEX = "backup.json"

        /** The last entry: a zip read as a stream does not tell that it was cut between two entries. */
        private const val END = "end"
        private const val FORMAT = "format"
        private const val FORMAT_NAME = "kirizuku-backup"
        private const val VERSION = "version"
        private const val CURRENT = 2
        private const val APP_VERSION = "appVersion"

        /** The entry of a [StoredFiles] that is one file. */
        private const val SELF = ".self"

        /** Some 80 of the longest Logcat recordings; the rest is small beside them. */
        private const val UNPACKED_BYTES_MAX = 2L * 1024 * 1024 * 1024

        /** Of an entry that is read into memory. The largest that the app writes is some hundred KiB. */
        private const val WHOLE_BYTES_MAX = 8 * 1024 * 1024
        internal const val ENTRIES_MAX = 16 * 1024
        private const val BUFFER_BYTES = 8 * 1024
    }
}
