package moe.shizuku.manager.log

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.storage.file

/** logcat, behind the one call the store makes; a recorder in tests. */
internal fun interface Logcat {
    /** Whether logcat took the line. */
    fun write(level: Level, line: String): Boolean
}

/** The clock and the lock state, which the store reads for every record. */
internal interface Host {
    fun wallMs(): Long

    fun uptimeMs(): Long

    fun userUnlocked(): Boolean
}

/** The store's file, and the old text log it replaces. */
internal interface StoreFiles {
    fun read(): List<String>

    fun append(line: String)

    /** Whole: a reader never sees half of the rewrite. */
    fun replace(lines: List<String>)

    /** The old log's lines, or null when there is none, or it cannot be read yet (before the first unlock). */
    fun legacy(): List<String>?

    fun removeLegacy()

    /** The last record collected from [spool], or null before the first. */
    fun collected(spool: Spooled): Collected?

    fun setCollected(spool: Spooled, last: Collected)
}

/** A spooled record, by its id and event: a `begun` and the work it opens share an id. */
internal data class Collected(val id: RecordId, val event: String) {
    override fun toString() = "${id.value} $event"

    companion object {
        fun parse(text: String): Collected? {
            val (id, event) = text.trim().split(' ', limit = 2).takeIf { it.size == 2 } ?: return null
            return id.toLongOrNull()?.let { Collected(RecordId(it), event) }
        }
    }
}

/** One record in the store: its line without the mirror state, and that state. */
internal data class Stored(
    val id: RecordId,
    val timeMs: Long,
    val level: Level,
    val event: String,
    val body: String,
    val mirror: Mirror,
) {
    /** UTF-8, as the file holds it: a device name or a legacy line can be outside ASCII. */
    val bytes: Int = body.encodeToByteArray().size + LINE_OVERHEAD

    val line: String by lazy { decode(body)?.record?.readable() ?: event }
}

/** The `logcat` field and the newline a stored line adds to its body. */
private const val LINE_OVERHEAD = 20

internal const val MAX_STORE_BYTES = 1024 * 1024

/** A rewrite frees a quarter, so that the records after it are only added to the file's end. */
private const val PRUNED_SHARE = 4

internal const val MAX_AGE_MS = 24 * 60 * 60 * 1000L

/**
 * The app's records, in its device-protected storage so they are kept from boot, before the first unlock. Bounded by
 * [maxBytes] and [maxAgeMs], dropping the oldest whole records first. Every record is mirrored to logcat as it is
 * written; one written before the unlock, or one logcat refused, stays [Mirror.PENDING] and is mirrored again after the
 * unlock, marked late, on the next write. Logcat's buffer drops lines before the unlock, so a line sent then is not
 * counted as there: the late copy is the one that is. A pending record the size bound drops first is not mirrored.
 */
internal class RecordStore(
    private val files: StoreFiles,
    private val logcat: Logcat,
    private val host: Host,
    private val environment: Environment,
    private val maxBytes: Int = MAX_STORE_BYTES,
    private val maxAgeMs: Long = MAX_AGE_MS,
) : Sink {

    private val lock = Any()

    private val ageSlackMs = maxAgeMs / PRUNED_SHARE

    /** Null until the file is first read: the read happens on the first use, not at construction. */
    private var stored: ArrayDeque<Stored>? = null

    override fun begun(id: RecordId, parent: RecordId?, kind: WorkKind) =
        write(stamp(id, parent, durationMs = null), Begun(kind))

    override fun work(id: RecordId, parent: RecordId?, record: Work, durationMs: Long) =
        write(stamp(id, parent, durationMs), record)

    override fun event(id: RecordId, parent: RecordId?, record: Record) =
        write(stamp(id, parent, durationMs = null), record)

    private fun stamp(id: RecordId, parent: RecordId?, durationMs: Long?) =
        Stamp(id, parent, host.wallMs(), host.uptimeMs(), host.userUnlocked(), durationMs)

    private fun write(stamp: Stamp, record: Record) {
        val rendered = render(envelope(environment, stamp, record.level), record)
        synchronized(lock) {
            val entries = loadLocked()
            val unlocked = stamp.userUnlocked
            val changed = migrateLocked(entries, unlocked) or catchUpLocked(entries, unlocked)
            // Before the unlock logcat takes the line but does not keep it for long, so it is not counted as there.
            val confirmed = logcat.write(record.level, rendered.line) && unlocked
            val mirror = if (confirmed) Mirror.DONE else Mirror.PENDING
            val entry = Stored(stamp.id, stamp.timeMs, record.level, rendered.event, rendered.line, mirror)
            entries.addLast(entry)
            val pruned = pruneLocked(entries, stamp.timeMs)
            persist { if (changed || pruned) files.replace(entries.map(::fileLine)) else files.append(fileLine(entry)) }
        }
    }

    private fun loadLocked(): ArrayDeque<Stored> =
        stored
            ?: ArrayDeque(runCatching { files.read() }.getOrDefault(emptyList()).mapNotNull(::parseStored)).also {
                stored = it
                if (pruneLocked(it, host.wallMs())) persist { files.replace(it.map(::fileLine)) }
            }

    /** The old text log, once, as `legacy` records in time order with what is already here. */
    private fun migrateLocked(entries: ArrayDeque<Stored>, unlocked: Boolean): Boolean {
        if (!unlocked) return false
        val lines = runCatching { files.legacy() }.getOrNull() ?: return false
        entries.replaceWith((entries + legacyRecords(lines)).sortedBy { it.timeMs })
        persist { files.replace(entries.map(::fileLine)) }
        val _ = runCatching { files.removeLegacy() }
        return true
    }

    private fun catchUpLocked(entries: ArrayDeque<Stored>, unlocked: Boolean): Boolean {
        if (!unlocked) return false
        var changed = false
        entries.indices.forEach { index ->
            val entry = entries[index]
            if (entry.mirror == PENDING) {
                val late = mirroredLate(entry.body)
                if (logcat.write(entry.level, late)) {
                    entries[index] = entry.copy(body = late, mirror = DONE)
                    changed = true
                }
            }
        }
        return changed
    }

    private fun pruneLocked(entries: ArrayDeque<Stored>, nowMs: Long): Boolean {
        val isOver = entries.sumOf { it.bytes } > maxBytes || entries.any { nowMs - it.timeMs > maxAgeMs + ageSlackMs }
        if (!isOver) return false
        val kept = prune(entries, nowMs, maxBytes - maxBytes / PRUNED_SHARE, maxAgeMs)
        entries.replaceWith(kept)
        return true
    }

    private fun ArrayDeque<Stored>.replaceWith(next: List<Stored>) {
        clear()
        addAll(next)
    }

    /** A store that cannot be written still mirrors to logcat; the next rewrite puts the file right. */
    private inline fun persist(write: () -> Unit) {
        try {
            write()
        } catch (_: IOException) {
            // Nothing to tell: telling would be another write to the same store.
        }
    }

    override fun entries(): List<Entry> {
        val nowMs = host.wallMs()
        val snapshot = synchronized(lock) { loadLocked().filter { nowMs - it.timeMs <= maxAgeMs } }
        val ended = snapshot.filter { it.event != BEGUN }.mapTo(HashSet()) { it.id }
        return snapshot.map { Entry(it, unfinished = it.event == BEGUN && it.id !in ended) }
    }

    override fun clear() =
        synchronized(lock) {
            loadLocked().clear()
            persist { files.replace(emptyList()) }
        }

    override fun export(file: File): Boolean {
        val nowMs = host.wallMs()
        val lines = synchronized(lock) { loadLocked().filter { nowMs - it.timeMs <= maxAgeMs }.map(::fileLine) }
        return runCatching {
                file.writeText(lines.joinToString("\n", postfix = "\n"))
                true
            }
            .getOrDefault(false)
    }

    override fun adopt(lines: String) =
        synchronized(lock) {
            val entries = loadLocked()
            val have = entries.mapTo(HashSet()) { Collected(it.id, it.event) }
            val others = lines.lineSequence().mapNotNull(::parseStored).filter { Collected(it.id, it.event) !in have }
            entries.replaceWith((entries + others).sortedBy { it.timeMs })
            pruneLocked(entries, host.wallMs())
            persist { files.replace(entries.map(::fileLine)) }
        }

    override fun collect(spool: Spooled, text: String): Int {
        val unlocked = host.userUnlocked()
        val spooled = text.lineSequence().mapNotNull(::parseStored).toList()
        return synchronized(lock) {
            // An unreadable cursor takes the whole spool again; the check against what is stored keeps it once.
            val last = runCatching { files.collected(spool) }.getOrNull()
            val entries = loadLocked()
            val have = entries.mapTo(HashSet()) { Collected(it.id, it.event) }
            val fresh = after(spooled, last).filter { Collected(it.id, it.event) !in have }
            if (fresh.isNotEmpty()) {
                entries.replaceWith((entries + fresh).sortedBy { it.timeMs })
                catchUpLocked(entries, unlocked)
                pruneLocked(entries, host.wallMs())
                persist { files.replace(entries.map(::fileLine)) }
            }
            spooled.lastOrNull()?.let { newest ->
                persist { files.setCollected(spool, Collected(newest.id, newest.event)) }
            }
            fresh.size
        }
    }

    companion object {
        fun forApp(context: Context): RecordStore {
            val app = context.applicationContext
            val users = app.getSystemService(UserManager::class.java)
            val host =
                object : Host {
                    override fun wallMs() = System.currentTimeMillis()

                    override fun uptimeMs() = SystemClock.elapsedRealtime()

                    override fun userUnlocked() = users?.isUserUnlocked != false
                }
            return RecordStore(
                files = AppStoreFiles(STORED_LOG_FILE.file(app), app, host),
                logcat = AndroidLogcat,
                host = host,
                environment = environmentOf(app),
            )
        }

        private fun environmentOf(context: Context) =
            Environment(
                pid = android.os.Process.myPid(),
                bootCount =
                    runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }
                        .getOrNull(),
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE.toLong(),
                apiLevel = Build.VERSION.SDK_INT,
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                device = Build.MODEL,
                buildFingerprint = Build.FINGERPRINT,
            )

        private class AppStoreFiles(private val file: File, private val app: Context, private val host: Host) :
            StoreFiles {
            override fun read(): List<String> = if (file.exists()) file.readLines() else emptyList()

            override fun append(line: String) = file.appendText(line + "\n")

            override fun replace(lines: List<String>) {
                val next = File(file.parentFile, "${file.name}.next")
                next.writeText(if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n"))
                if (!next.renameTo(file)) throw IOException("could not replace ${file.name}")
            }

            override fun legacy(): List<String>? {
                if (!host.userUnlocked()) return null
                val old = STORED_OLD_LOG.file(app)
                return if (old.exists()) old.readLines() else null
            }

            override fun removeLegacy() {
                STORED_OLD_LOG.file(app).delete()
            }

            /** Beside the store, one per spool, so collection resumes where it left off across restarts. */
            private fun cursor(spool: Spooled) = File(file.parentFile, spool.cursorFile)

            override fun collected(spool: Spooled): Collected? =
                cursor(spool).takeIf { it.exists() }?.let { Collected.parse(it.readText()) }

            override fun setCollected(spool: Spooled, last: Collected) = cursor(spool).writeText(last.toString())
        }
    }
}

internal const val BEGUN = "begun"

/** Drops records older than [maxAgeMs], then the oldest whole records until the rest fit in [maxBytes]. */
internal fun prune(entries: List<Stored>, nowMs: Long, maxBytes: Int, maxAgeMs: Long): List<Stored> {
    val fresh = entries.filter { nowMs - it.timeMs <= maxAgeMs }
    var bytes = fresh.sumOf { it.bytes }
    return fresh.dropWhile { entry ->
        (bytes > maxBytes).also { over -> if (over) bytes -= entry.bytes }
    }
}

/**
 * The records of [spool] (oldest first) after the one [last] names; all of them when it is not there, since a spool
 * drops its oldest records first.
 */
internal fun after(spool: List<Stored>, last: Collected?): List<Stored> {
    val index = spool.indexOfLast { it.id == last?.id && it.event == last.event }
    return if (index < 0) spool else spool.drop(index + 1)
}

internal fun fileLine(stored: Stored): String =
    withField(stored.body, "\"logcat\":\"${stored.mirror.name.lowercase()}\"")

internal fun mirroredLate(body: String): String = withField(body, "\"mirrored_late\":true")

private fun withField(body: String, field: String): String = body.dropLast(1) + "," + field + "}"

internal fun parseStored(line: String): Stored? {
    val fields = runCatching { recordJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
    val mirror = if ((fields["logcat"] as? JsonPrimitive)?.content == "done") Mirror.DONE else Mirror.PENDING
    val body = JsonObject(fields - "logcat").toString()
    val decoded = decode(body) ?: return null
    return Stored(decoded.envelope.id, decoded.envelope.timeMs, decoded.envelope.level, decoded.event, body, mirror)
}

/** The old log's `at␟level␟tag␟message` lines as `legacy` records at their own times, already in logcat back then. */
internal fun legacyRecords(lines: List<String>): List<Stored> = lines.mapNotNull { line ->
    val parts = line.split(LEGACY_SEPARATOR, limit = LEGACY_FIELDS)
    val at = parts.takeIf { it.size == LEGACY_FIELDS }?.first()?.toLongOrNull() ?: return@mapNotNull null
    val levelChar = parts[1].firstOrNull() ?: 'I'
    val level = if (levelChar == 'E') Level.ERROR else Level.INFO
    val id = RecordId.next()
    val envelope = Envelope(schema = SCHEMA_VERSION, id = id, level = level, timeMs = at, process = Process.APP)
    val rendered = render(envelope, Legacy("$levelChar ${parts[2]}: ${parts[3]}"))
    Stored(id, at, level, rendered.event, rendered.line, DONE)
}

private const val LEGACY_SEPARATOR = '\u001F'
private const val LEGACY_FIELDS = 4

/** logcat under one tag, the record's JSON as the message and its level as the priority. */
private object AndroidLogcat : Logcat {
    private const val TAG = "kirizuku"

    override fun write(level: Level, line: String): Boolean =
        android.util.Log.println(
            when (level) {
                INFO -> android.util.Log.INFO
                ERROR -> android.util.Log.ERROR
            },
            TAG,
            line,
        ) > 0
}
