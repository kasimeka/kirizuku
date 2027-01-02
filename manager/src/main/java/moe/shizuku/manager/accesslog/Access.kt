package moe.shizuku.manager.accesslog

import kotlin.time.Duration.Companion.days
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** What the log is about, each with the app ops that stand for it. */
internal enum class Access(val wire: String, val ops: Set<String>) {
    CAMERA("camera", setOf("CAMERA")),
    MICROPHONE("microphone", setOf("RECORD_AUDIO")),
    LOCATION("location", setOf("FINE_LOCATION", "COARSE_LOCATION")),
    CONTACTS("contacts", setOf("READ_CONTACTS", "WRITE_CONTACTS")),
    CALENDAR("calendar", setOf("READ_CALENDAR", "WRITE_CALENDAR")),
    CLIPBOARD("clipboard", setOf("READ_CLIPBOARD"));

    companion object {
        private val BY_OP = entries.flatMap { access -> access.ops.map { it to access } }.toMap()

        fun ofOp(op: String): Access? = BY_OP[op]

        fun ofWire(wire: String): Access? = entries.firstOrNull { it.wire == wire }
    }
}

/** One thing that an app does, in one way: what is new about a [Use] is that its kind was never seen. */
internal data class UseKind(
    val app: UserPackage,
    val access: Access,
    val isInFront: Boolean,
    val isRefused: Boolean,
)

/** [stamp] is the time as the camera's log writes it, which stays the same when the phone's time zone does not. */
internal data class Use(val kind: UseKind, val atMs: Long, val durationMs: Long?, val stamp: String? = null)

internal data class LoggedUse(val use: Use, val isFirst: Boolean)

internal data class Traffic(val receivedBytes: Long, val sentBytes: Long) {
    /** Null when the counters began anew meanwhile, as after a restart of the phone. */
    operator fun minus(before: Traffic): Traffic? =
        Traffic(receivedBytes - before.receivedBytes, sentBytes - before.sentBytes).takeIf {
            it.receivedBytes >= 0 && it.sentBytes >= 0
        }
}

/** From when [app] came to the front until it left it. */
internal data class Visit(val app: UserPackage, val fromMs: Long, val toMs: Long, val traffic: Traffic?)

/** Ids below this one are the system's own, which are no app that the user could judge. */
private const val FIRST_APP_ID = 10_000
private const val IDS_PER_USER = 100_000

@JvmInline
internal value class AppUid(val value: Int) {
    val user: UserId
        get() = UserId(value / IDS_PER_USER)

    val isApp: Boolean
        get() = value % IDS_PER_USER >= FIRST_APP_ID

    companion object {
        private val NAMED = Regex("u(\\d+)a(\\d+)")

        /** As `dumpsys` writes it: `1000`, or `u10a149` for an app. Null for what is neither. */
        fun parse(text: String): AppUid? {
            val named = NAMED.matchEntire(text)
            val value =
                if (named == null) text.toIntOrNull()
                else {
                    val (user, app) = named.destructured
                    user.toInt() * IDS_PER_USER + FIRST_APP_ID + app.toInt()
                }
            return value?.let(::AppUid)
        }
    }
}

internal val LOG_KEPT_MS = 90.days.inWholeMilliseconds

/** From when uses are for the log. What is older than it keeps would be forgotten at once, and be news again. */
internal fun logFrom(sinceMs: Long?, nowMs: Long): Long = maxOf(sinceMs ?: 0, nowMs - LOG_KEPT_MS)

/** The camera's own log has whole seconds, so what came right after another event can seem to be before it. */
internal const val CAMERA_STEP_MS = 1_000L
