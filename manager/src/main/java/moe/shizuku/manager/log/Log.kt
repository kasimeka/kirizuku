package moe.shizuku.manager.log

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * kirizuku's only log. Work opens a record with [work] (or [open] when it spans calls) and adds to it as it goes; the
 * record is written once when the work ends, on every path. Things that are not work are single records through
 * [event]. Every record is stored from boot and mirrored to logcat under one tag.
 */
object Log {

    /** Where records go: the store once [init] has run, and nowhere before (nothing logs before the application). */
    @PublishedApi @Volatile internal var sink: Sink = Sink.Nowhere

    fun init(context: Context) {
        sink = RecordStore.forApp(context)
    }

    fun event(record: Record, parent: RecordId? = null) = sink.event(RecordId.next(), parent, record)

    /** Runs [block] as one unit of work: [record] is written when it returns or throws, once. */
    // Rethrown at once: the catch only notes the failure in the record.
    @Suppress("TooGenericExceptionCaught")
    inline fun <R : Work, T> work(record: R, parent: RecordId? = null, block: (RecordId) -> T): T {
        val id = RecordId.next()
        val begunAt = System.nanoTime()
        if (record is LongWork) sink.begun(id, parent, record.kind)
        try {
            return block(id)
        } catch (e: Throwable) {
            noteFailure(record, e)
            throw e
        } finally {
            sink.work(id, parent, record, (System.nanoTime() - begunAt) / NANOS_PER_MILLI)
        }
    }

    /** For work that outlives one call: [Opened.end] writes it. */
    fun <R : Work> open(record: R, parent: RecordId? = null): Opened<R> {
        val opened = Opened(record, RecordId.next(), parent, System.nanoTime())
        if (record is LongWork) sink.begun(opened.id, parent, record.kind)
        return opened
    }

    @PublishedApi
    internal fun noteFailure(record: Work, error: Throwable) {
        if (error is CancellationException) record.cancelled()
        else if (record.error == null) record.error = ErrorClass.of(error)
    }

    /** Oldest first. */
    fun entries(): List<Entry> = sink.entries()

    fun clear() {
        sink.clear()
        event(LogCleared)
    }

    /** Adds the records of another store's [export] that are not here yet, in time order. */
    internal fun adopt(lines: String) = sink.adopt(lines)

    /** The store as JSON lines. False when nothing could be written. */
    fun export(file: File): Boolean = sink.export(file)

    /**
     * The records of the server's or the starter's [spool], as it reads ([text], null when it could not be read): the
     * ones after the last taken from it are added in time order, and those logcat may not have are mirrored now, marked
     * late. How many were added.
     */
    internal fun collect(spool: Spooled, text: String?): Int = text?.let { sink.collect(spool, it) } ?: 0

    @PublishedApi internal const val NANOS_PER_MILLI = 1_000_000L
}

/** One stored record, for the log screen. */
class Entry
internal constructor(
    private val stored: Stored,
    /** A `begun` whose work never wrote its end. */
    val unfinished: Boolean,
) {
    val id: RecordId
        get() = stored.id

    val level: Level
        get() = stored.level

    val timeMs: Long
        get() = stored.timeMs

    val event: String
        get() = stored.event

    /** Its own among the stored records: work has its id twice, once as `begun`. */
    val key: String
        get() = Collected(id, event).toString()

    /** One readable line. */
    val line: String
        get() = stored.line

    /** The whole record, as stored. */
    val json: String
        get() = fileLine(stored)

    /** [json] laid out one field per line, for reading. */
    fun prettyJson(): String =
        runCatching { prettyJson.encodeToString(JsonElement.serializer(), prettyJson.parseToJsonElement(json)) }
            .getOrDefault(json)
}

@OptIn(ExperimentalSerializationApi::class)
private val prettyJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

/** Work begun by [Log.open], written once by [end]; a second [end] is a bug and fails. */
class Opened<R : Work>
internal constructor(val record: R, val id: RecordId, private val parent: RecordId?, private val begunAt: Long) {
    @Volatile private var ended = false

    fun end() {
        check(!ended) { "a unit of work ends once" }
        ended = true
        Log.sink.work(id, parent, record, (System.nanoTime() - begunAt) / Log.NANOS_PER_MILLI)
    }

    fun fail(error: Throwable) = Log.noteFailure(record, error)
}

/** What the logger writes into; the store, or a recorder in tests. */
@PublishedApi
internal interface Sink {
    fun begun(id: RecordId, parent: RecordId?, kind: WorkKind)

    fun work(id: RecordId, parent: RecordId?, record: Work, durationMs: Long)

    fun event(id: RecordId, parent: RecordId?, record: Record)

    fun entries(): List<Entry> = emptyList()

    fun clear() = Unit

    fun export(file: File): Boolean = false

    fun adopt(lines: String) = Unit

    fun collect(spool: Spooled, text: String): Int = 0

    object Nowhere : Sink {
        override fun begun(id: RecordId, parent: RecordId?, kind: WorkKind) = Unit

        override fun work(id: RecordId, parent: RecordId?, record: Work, durationMs: Long) = Unit

        override fun event(id: RecordId, parent: RecordId?, record: Record) = Unit
    }
}
