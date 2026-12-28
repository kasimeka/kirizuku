package moe.shizuku.manager.toolbox.log

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.log.CaptureEvent
import moe.shizuku.manager.log.CaptureWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.utils.newShellProcess

internal val STORED_RECORDINGS = StoredFiles("logcat", Area.EXTERNAL, Keeping.KEPT)

/**
 * The device log through the shell (`READ_LOGS` is signature|privileged since 4.1). The screen gets a bounded ring, the
 * file gets everything. One capture at a time.
 */
object Logcat {

    internal const val MAX_LINES = 3000

    private const val MAX_MILLIS = 60 * 60 * 1000L
    private const val MAX_BYTES = 24L * 1024 * 1024
    private const val BYTES_PER_KB = 1024

    private const val BACKFILL = 40
    private const val LIVE_SPACING_MS = 250L

    /** [id] is the list key: lines identical in every field are common, and Compose rejects repeated keys. */
    data class Line(
        val at: Long,
        val level: Char,
        val pid: Int,
        val tag: String,
        val message: String,
        val crash: Boolean = false,
        val id: Long = 0,
        /** What goes in the file: logcat's own stamp carries the date, [at] does not. */
        val raw: String = "",
    ) {
        val text: String
            get() = "${clockTime(at)} $level/$tag(${pid}): $message"

        fun contains(query: String): Boolean =
            tag.contains(query, ignoreCase = true) || message.contains(query, ignoreCase = true)
    }

    sealed interface Scope {
        val label: String

        data class App(
            val packageName: String,
            override val label: String,
            val uid: Int,
        ) : Scope

        data object Device : Scope {
            override val label = "device"
        }
    }

    data class Session(
        val file: File,
        val packageName: String,
        val startedAt: Long,
        val bytes: Long,
    ) {
        val name: String
            get() = file.name
    }

    data class State(
        val running: Boolean = false,
        val scopeLabel: String = "",
        val bytes: Long = 0L,
        val file: File? = null,
        val stoppedBy: StopReason? = null,
    )

    enum class StopReason {
        SIZE,
        TIME,
        ENDED,
    }

    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Capture(val process: Process, val file: File, val startedAt: Long) {
        @Volatile var written = 0L
        var reader: Job? = null
    }

    /** Changed under this object's lock; a reader that is not of this one has nothing more to say. */
    @Volatile private var current: Capture? = null

    private val ids = AtomicLong()

    internal fun nextId(): Long = ids.incrementAndGet()

    private val ring = ArrayDeque<Line>()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun isRunning(): Boolean = current != null

    private val changes = Changes()

    /** Until the capture is over. */
    val followed = Followed.Changing(changes) { !_state.value.running }

    private val turns = Changes()

    /** As [followed], for whoever does not read the lines: woken as a capture starts and ends, by no line. */
    val followedTurns = Followed.Changing(turns) { !_state.value.running }

    /** What a screen shows of the capture that runs or ran last. */
    data class Live(
        /** Those that contain what is looked for. */
        val lines: List<Line>,
        /** Of the newest crash, in [lines]. */
        val crashAt: Int?,
        /** Of all lines, before any is left out. */
        val count: Int,
        val bytes: Long,
        val isRunning: Boolean,
    )

    fun liveNow(query: String?): Live {
        val kept = synchronized(ring) { ring.toList() }
        val lines = if (query == null) kept else kept.filter { it.contains(query) }
        val state = _state.value
        return Live(
            lines = lines,
            crashAt = lines.indexOfLast { it.crash }.takeIf { it >= 0 },
            count = kept.size,
            bytes = state.bytes,
            isRunning = state.running,
        )
    }

    /** Lines that come faster than [LIVE_SPACING_MS] are shown together. */
    fun live(query: String?): Flow<Live> =
        changes.count
            .transform { _ ->
                emit(liveNow(query))
                delay(LIVE_SPACING_MS)
            }
            .conflate()
            .flowOn(Dispatchers.Default)

    val lineCount: Int
        get() = synchronized(ring) { ring.size }

    /** The newest [limit] of the lines after the one with id [after], or of all. */
    fun lines(after: Long?, limit: Int): List<Line> =
        synchronized(ring) { ring.takeLastWhile { after == null || it.id > after } }.takeLast(limit)

    /** False when one is already running or there is no shell. */
    @Synchronized
    fun start(context: Context, scope: Scope): Boolean {
        if (current != null) return false
        val process = newShellProcess(command(scope)) ?: return false

        val dir = directory(context)
        val _ = runCatching { dir.mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "$stamp-${scope.label.replace('/', '_')}.log")
        val started = System.currentTimeMillis()

        if (!runCatching { file.writeText(header(scope, started)) }.isSuccess) {
            val _ = runCatching { process.destroy() }
            return false
        }

        val capture = Capture(process, file, started)
        current = capture
        synchronized(ring) { ring.clear() }
        show { State(running = true, scopeLabel = scope.label, file = file) }

        Log.event(CaptureEvent(STARTED))

        capture.reader = work.launch { read(capture) }
        return true
    }

    private fun read(capture: Capture) {
        try {
            capture.file.bufferedWriter().use { writer ->
                capture.process.inputStream.bufferedReader().forEachLine { raw ->
                    val line = parse(raw, System.currentTimeMillis()).copy(id = nextId())
                    append(capture, line, writer)

                    if (capture.written >= MAX_BYTES) {
                        stop(capture, SIZE)
                    } else if (System.currentTimeMillis() - capture.startedAt >= MAX_MILLIS) {
                        stop(capture, TIME)
                    }
                }
            }
        } catch (tr: IOException) {
            Log.event(CaptureEvent(READ_FAILED, error = ErrorClass.of(tr)))
        } finally {
            stop(capture, ENDED)
        }
    }

    fun stop() {
        current?.let { stop(it, reason = null) }
    }

    /** Does nothing about one that is over already. */
    @Synchronized
    private fun stop(capture: Capture, reason: StopReason?) {
        if (current !== capture) return
        current = null

        val _ = runCatching { capture.process.destroy() }

        show { it.copy(running = false, bytes = capture.written, stoppedBy = reason) }
        val what =
            when (reason) {
                SIZE -> CaptureWhat.STOPPED_SIZE
                TIME -> CaptureWhat.STOPPED_TIME
                ENDED -> CaptureWhat.STOPPED_ENDED
                null -> CaptureWhat.STOPPED
            }
        Log.event(CaptureEvent(what, kilobytes = capture.written / BYTES_PER_KB))

        // Also for a reader parked on a stream that never ends.
        capture.reader?.cancel()
    }

    fun clearStopReason() {
        show { it.copy(stoppedBy = null) }
    }

    // `MM-DD HH:MM:SS.mmm PID TID LEVEL TAG: message`; other lines (buffer separators, crash output) are kept unparsed.
    private const val PID_GROUP = 3
    private const val LEVEL_GROUP = 5
    private const val TAG_GROUP = 6
    private const val MESSAGE_GROUP = 7

    private val LINE =
        Regex(
            "^(\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+(\\d+)\\s+" +
                "([VDIWEFAS])\\s+(.*?):\\s?(.*)$"
        )

    fun parse(raw: String, at: Long): Line {
        val match = LINE.matchEntire(raw) ?: return Line(at, 'I', 0, "", raw, crash = isCrash(raw), raw = raw)
        val message = match.groupValues[MESSAGE_GROUP]

        return Line(
            at = at,
            level = match.groupValues[LEVEL_GROUP].firstOrNull() ?: 'I',
            pid = match.groupValues[PID_GROUP].toIntOrNull() ?: 0,
            // logcat pads tags to a fixed width.
            tag = match.groupValues[TAG_GROUP].trim(),
            message = message,
            crash = isCrash(message),
            raw = raw,
        )
    }

    /** The stamp has no year, so it comes from [fallback], the capture's start, which also stands in for no stamp. */
    private fun stampOf(raw: String, fallback: Long): Long {
        val parsed = runCatching { STAMP.parse(raw.take(18)) }.getOrNull() ?: return fallback
        return Calendar.getInstance()
            .apply {
                timeInMillis = parsed.time
                set(Calendar.YEAR, Calendar.getInstance().apply { timeInMillis = fallback }.get(Calendar.YEAR))
            }
            .timeInMillis
    }

    /** The line announcing a crash, so "jump to next crash" needs no stack parsing. */
    private val CRASH_MARKERS =
        listOf(
            "FATAL EXCEPTION",
            "Fatal signal",
            "ANR in ",
            "beginning of crash",
            "Process: ",
            "signal 6",
            "signal 11",
        )

    fun isCrash(message: String): Boolean = CRASH_MARKERS.any { message.contains(it, ignoreCase = false) }

    /** `--uid`, not `--pid`: an app has several processes, and its pid changes each crash. `-T` adds some context. */
    private fun command(scope: Scope): String =
        when (scope) {
            is App -> "logcat -v threadtime --uid=${scope.uid} -T $BACKFILL"
            Device -> "logcat -v threadtime -T $BACKFILL"
        }

    private fun header(scope: Scope, startedAt: Long): String {
        val packageName = (scope as? App)?.packageName.orEmpty()
        return "$MARK scope=${scope.label} package=$packageName started=$startedAt\n"
    }

    private const val MARK = "#shizuku-logcat"

    private val STAMP = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun append(capture: Capture, line: Line, writer: Writer) {
        synchronized(ring) {
            if (current !== capture) return
            ring.addLast(line)
            if (ring.size > MAX_LINES) ring.removeFirst()
        }

        val text = (line.raw.ifEmpty { line.text }) + "\n"
        capture.written += text.length
        val _ = runCatching {
            writer.write(text)
            writer.flush()
        }

        show { if (current === capture) it.copy(bytes = capture.written) else it }
    }

    private fun show(change: (State) -> State) {
        val before = _state.getAndUpdate(change)
        changes.mark()
        if (_state.value.copy(bytes = before.bytes) != before) turns.mark()
    }

    private fun directory(context: Context): File = STORED_RECORDINGS.file(context)

    /** Newest first. */
    fun sessions(context: Context): List<Session> {
        val dir = directory(context)
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return emptyList()

        return files
            .filter { it.isFile && it.name.endsWith(".log") }
            .sortedByDescending { it.name }
            .map { file ->
                val head = runCatching { file.bufferedReader().use { it.readLine() } }.getOrNull()
                val packageName = head?.substringAfter("package=", "")?.substringBefore(' ') ?: ""
                val started =
                    head?.substringAfter("started=", "")?.substringBefore(' ')?.toLongOrNull() ?: file.lastModified()
                Session(
                    file = file,
                    packageName = packageName,
                    startedAt = started,
                    bytes = file.length(),
                )
            }
    }

    fun delete(session: Session): Boolean {
        if (session.file == current?.file) return false
        return runCatching { session.file.delete() }.getOrDefault(false)
    }

    /** The last [limit] lines. */
    fun read(session: Session, limit: Int = MAX_LINES): List<Line> {
        val lines = mutableListOf<Line>()
        val at = session.startedAt
        val _ = runCatching {
            session.file.bufferedReader().use { reader ->
                var first = true
                var id = 0L
                reader.forEachLine { raw ->
                    if (first) {
                        first = false
                        if (raw.startsWith(MARK)) return@forEachLine
                    }
                    lines.add(parse(raw, stampOf(raw, at)).copy(id = ++id))
                    if (lines.size > limit) lines.removeAt(0)
                }
            }
        }
        return lines
    }
}

/** A moment as the log screens show it: the time of day, to the millisecond. */
internal fun clockTime(at: Long): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(at))
