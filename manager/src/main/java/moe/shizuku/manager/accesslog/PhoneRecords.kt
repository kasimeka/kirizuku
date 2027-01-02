package moe.shizuku.manager.accesslog

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.days
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** What Android itself records, as its services print it. */
internal object PhoneRecords {
    private const val SECTION = "==kirizuku=="
    private const val TRAFFIC = "mAppUidStatsMap"

    /** Every op's heading is among the lines, or the times below one would be taken for those of the op before it. */
    internal const val OP_LINES = "^ *(Uid [u0-9]|Package |[A-Z0-9_]+ \\(|Access: |Reject: )"

    /** All in one command, and only the lines that [parse] reads of a dump that can have a megabyte. */
    val COMMAND: String =
        "dumpsys appops | grep -E '$OP_LINES'; echo $SECTION; " +
            "dumpsys media.camera | grep -E ' : (CONNECT|DISCONNECT|REJECT) '; echo $SECTION; " +
            "dumpsys netstats | sed -n '/^ *$TRAFFIC:/,/^ *mStatsMap/p'"

    /** [traffic] is null on versions that do not say. */
    data class Read(val uses: List<Use>, val camera: List<CameraUse>, val traffic: Map<AppUid, Traffic>?) {
        fun trafficOf(uid: AppUid?): Traffic? =
            if (uid == null || traffic == null) null else traffic[uid] ?: Traffic(0, 0)
    }

    /** Null when it is not the answer to [COMMAND]. */
    fun parse(output: String, zone: ZoneId, nowMs: Long): Read? {
        val parts = output.split(SECTION)
        if (parts.size != PARTS) return null
        return Read(lastUses(parts[0], zone), cameraUses(parts[1], zone, nowMs), traffic(parts[2]))
    }

    private const val PARTS = 3
    private val OP = Regex("([A-Z0-9_]+) \\(.*")
    private val LAST = Regex("(Access|Reject): \\[([a-z]+)-[a-z]+] ?(\\S+ \\S+)(?: \\(\\S+\\))?(?: duration=(\\S+))?.*")
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    /** On the screen. An app that only has a service in the foreground is not seen by anybody. */
    private const val ON_TOP = "top"

    /** The last time of each app, op and state, which Android keeps whatever it does with its history. */
    fun lastUses(dump: String, zone: ZoneId): List<Use> {
        var access: Access? = null
        return opLines(dump)
            .mapNotNull { line ->
                if (line.text.startsWith("Package ")) access = null
                OP.matchEntire(line.text)?.let { access = Access.ofOp(it.groupValues[1]) }
                access?.let { lastUse(line, it, zone) }
            }
            // Several ops, or the same one through another app, stand for one thing that the app did.
            .groupBy { it.kind }
            .map { (_, same) -> same.maxBy { it.atMs } }
    }

    private fun lastUse(line: OpLine, access: Access, zone: ZoneId): Use? {
        val app = line.app?.takeIf { line.uid?.isApp == true }
        val match = LAST.matchEntire(line.text)
        if (app == null || match == null) return null
        val (what, state, time) = match.destructured.toList()
        val kind = UseKind(app, access, isInFront = state == ON_TOP, isRefused = what == "Reject")
        return millisOf(time, TIME, zone)?.let { Use(kind, it, durationOf(match.groupValues.last())) }
    }

    private val DURATION_PART = Regex("(\\d+)(ms|[dhms])")
    private val UNIT_MS = mapOf("d" to 86_400_000L, "h" to 3_600_000L, "m" to 60_000L, "s" to 1_000L, "ms" to 1L)

    /** As in `+2m9s843ms`. */
    fun durationOf(text: String): Long? =
        DURATION_PART.findAll(text)
            .sumOf { part -> part.groupValues[1].toLong() * UNIT_MS.getValue(part.groupValues[2]) }
            .takeIf { it > 0 }

    private val CAMERA =
        Regex(
            "(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d) : (CONNECT|DISCONNECT|REJECT) device \\S+ client for package (\\S+) .*"
        )
    private val CAMERA_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** The camera's log names neither the user nor the year. */
    data class CameraUse(
        val packageName: String,
        val isRefused: Boolean,
        val atMs: Long,
        val durationMs: Long?,
        val stamp: String,
    )

    /** The latest line comes first. */
    fun cameraUses(log: String, zone: ZoneId, nowMs: Long): List<CameraUse> {
        val endedAt = mutableMapOf<String, Long>()
        return log.lineSequence()
            .mapNotNull { CAMERA.matchEntire(it.trim()) }
            .mapNotNull { match ->
                val (time, what, packageName) = match.destructured
                val atMs = cameraTime(time, zone, nowMs) ?: return@mapNotNull null
                when (what) {
                    "DISCONNECT" -> {
                        endedAt[packageName] = atMs
                        null
                    }
                    "CONNECT" -> {
                        val lasted = endedAt.remove(packageName)?.let { it - atMs }?.takeIf { it > 0 }
                        CameraUse(packageName, isRefused = false, atMs, lasted, stamp = time)
                    }
                    else -> CameraUse(packageName, isRefused = true, atMs, durationMs = null, stamp = time)
                }
            }
            .toList()
    }

    private fun cameraTime(time: String, zone: ZoneId, nowMs: Long): Long? {
        val year = Instant.ofEpochMilli(nowMs).atZone(zone).year
        return listOf(year, year - 1)
            .mapNotNull { millisOf("$it-$time", CAMERA_TIME, zone) }
            .firstOrNull { it <= nowMs + 1.days.inWholeMilliseconds }
    }

    private fun millisOf(text: String, format: DateTimeFormatter, zone: ZoneId): Long? =
        try {
            LocalDateTime.parse(text, format).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            null
        }

    private val COUNTERS = Regex("(\\d+) (\\d+) \\d+ (\\d+) \\d+")

    /** What went through the network for each app since the phone started. */
    fun traffic(table: String): Map<AppUid, Traffic>? =
        table
            .takeIf { TRAFFIC in it }
            ?.lineSequence()
            ?.mapNotNull { COUNTERS.matchEntire(it.trim())?.destructured }
            ?.associate { (uid, received, sent) -> AppUid(uid.toInt()) to Traffic(received.toLong(), sent.toLong()) }
}

/** A line of `dumpsys appops`, with the uid and, within one, the package that it is about. */
internal data class OpLine(val uid: AppUid?, val packageName: String?, val text: String) {
    val app: UserPackage?
        get() = if (uid == null || packageName == null) null else UserPackage(uid.user, packageName)
}

internal fun opLines(dump: String): Sequence<OpLine> =
    dump.lineSequence().map(String::trim).runningFold(OpLine(uid = null, packageName = null, text = "")) { last, text ->
        when {
            text.startsWith("Uid ") -> OpLine(AppUid.parse(text.removePrefix("Uid ").substringBefore(':')), null, text)
            text.startsWith("Package ") ->
                last.copy(packageName = text.removePrefix("Package ").substringBefore(':'), text = text)
            else -> last.copy(text = text)
        }
    }

/** Android says of the camera neither who the user is nor whether the app was on the screen. */
internal fun PhoneRecords.CameraUse.toUse(user: UserId, isInFront: Boolean): Use =
    Use(UseKind(UserPackage(user, packageName), Access.CAMERA, isInFront, isRefused), atMs, durationMs, stamp)
