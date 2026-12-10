package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.HidingWatchCore.WatchDelay

/** A time on the elapsed-realtime clock: monotonic, and still counting while the phone sleeps. */
@JvmInline
value class ElapsedMs(val value: Long) {
    operator fun plus(ms: Long) = Deadline(value + ms)
}

/** When a hold ends, on the same clock as [ElapsedMs], so a wall-clock time cannot stand in for it. */
@JvmInline
value class Deadline(val elapsedMs: Long) : Comparable<Deadline> {
    override fun compareTo(other: Deadline) = elapsedMs.compareTo(other.elapsedMs)

    fun hasPassed(now: ElapsedMs) = elapsedMs <= now.value

    fun millisAfter(now: ElapsedMs) = elapsedMs - now.value

    /** Never earlier than it was, and never past [cap]. */
    fun extended(byMs: Long, cap: Deadline) = Deadline(maxOf(elapsedMs, minOf(elapsedMs + byMs, cap.elapsedMs)))
}

/** A grace of 1 to 30 minutes; the only way in is [of], so 0 and "unset" are never a number. */
@JvmInline
value class GraceMinutes private constructor(val value: Int) {
    val millis: Long
        get() = value * MS_PER_MINUTE

    companion object {
        const val MIN = 1
        const val MAX = 30
        const val MS_PER_MINUTE = 60_000L

        val ONE = GraceMinutes(MIN)

        val all: List<GraceMinutes> = (MIN..MAX).map(::GraceMinutes)

        fun of(minutes: Int): GraceMinutes? = if (minutes in MIN..MAX) GraceMinutes(minutes) else null
    }
}

/** How long a listed app's signals stay hidden after it leaves the front. */
sealed interface Grace {
    data object Off : Grace

    data class For(val minutes: GraceMinutes) : Grace

    companion object {
        val DEFAULT: Grace = For(GraceMinutes.ONE)

        private const val OFF = "off"

        fun parse(stored: String?): Grace? =
            if (stored == OFF) Off else stored?.toIntOrNull()?.let(GraceMinutes::of)?.let(::For)

        fun render(grace: Grace): String =
            when (grace) {
                Off -> OFF
                is For -> grace.minutes.value.toString()
            }

        /** Stored as `package=grace`; an entry that does not parse is dropped, so the app falls back to the default. */
        fun parseOverrides(stored: Set<String>): Map<String, Grace> =
            stored
                .mapNotNull { entry ->
                    val split = entry.lastIndexOf('=')
                    if (split <= 0) null else parse(entry.substring(split + 1))?.let { entry.substring(0, split) to it }
                }
                .toMap()

        fun renderOverrides(overrides: Map<String, Grace>): Set<String> =
            overrides.map { (app, grace) -> "$app=${render(grace)}" }.toSet()
    }
}

/** Asked of a hold from its notification; taken by the next pass. */
enum class GraceRequest {
    RESTORE_NOW,
    ADD_MINUTE,
}

/** Why a hold ended before its app came back. */
enum class HoldEnd {
    EXPIRED,
    CLOSED_BY_USER,
    UNLISTED,
    RESTORED_NOW,
}

sealed interface HoldChange {
    val app: String

    /** The app left the front and its countdown began. */
    data class Started(override val app: String, val grace: GraceMinutes) : HoldChange

    data class Ended(override val app: String, val why: HoldEnd) : HoldChange

    data class Extended(override val app: String, val until: Deadline) : HoldChange
}

/**
 * Every hold, by package, and the app that was in front at the last pass. Written only by [HidingGrace.pass], and kept
 * in memory only: a restarted process has none and restores.
 */
data class GraceState(val holds: Map<String, Deadline>, val front: String?) {
    companion object {
        val EMPTY = GraceState(emptyMap(), null)
    }
}

/** What one pass of the watch saw. */
data class GraceObservation(
    val now: ElapsedMs,
    /** The app in front (an opening app, or the last one across an overlay), or null; not one the user closed. */
    val front: String?,
    /** Every app on an enabled list, with its grace: the override if it has one, else the default. */
    val listed: Map<String, Grace>,
    /** Apps the user closed since their hiding began. */
    val closed: Set<String>,
    val requests: Set<GraceRequest>,
)

data class GracePass(
    val state: GraceState,
    /** The held apps and the listed app in front: a signal is hidden while any of them lists it. */
    val hideFor: Set<String>,
    val next: WatchDelay,
    val changes: List<HoldChange>,
) {
    val holds: Map<String, Deadline>
        get() = state.holds
}

/** What the one countdown notification shows: held apps not in front, by deadline, and when the last one ends. */
data class HoldNotice(val apps: List<String>, val endsAt: Deadline)

/** The pure core of hiding's grace: no Android, no clock but the one it is handed. */
object HidingGrace {

    /** "+1 min" stops adding once a hold is this far away. */
    private val CAP_MS = GraceMinutes.MAX * GraceMinutes.MS_PER_MINUTE

    fun graceFor(app: String, default: Grace, overrides: Map<String, Grace>): Grace = overrides[app] ?: default

    fun pass(state: GraceState, seen: GraceObservation): GracePass {
        val front = seen.front
        val (requested, answered) = answer(state.holds, seen)
        val armed = if (front == null) requested else arm(requested, front, seen)
        val leaving =
            state.front
                ?.takeIf { it != front && it in armed }
                ?.let { left -> leaving(left, seen)?.let { HoldChange.Started(left, it) } }
        // The countdown starts now, not at the last pass that saw the app: those may be minutes apart.
        val counting = armed + listOfNotNull(leaving?.let { it.app to seen.now + it.grace.millis })
        val ends = counting.mapNotNull { (app, deadline) -> endOf(app, deadline, seen)?.let { app to it } }.toMap()
        val holds = counting - ends.keys
        val started = leaving?.takeIf { it.app !in ends }

        val next = GraceState(holds, front)
        return GracePass(
            state = next,
            hideFor = holds.keys + setOfNotNull(front?.takeIf { it in seen.listed }),
            next = wakeAt(next)?.let { WatchDelay.PollAfter(it.millisAfter(seen.now)) } ?: WaitForEvent,
            changes = answered + ends.map { (app, why) -> HoldChange.Ended(app, why) } + listOfNotNull(started),
        )
    }

    /** "Restore now" wins over "+1 min" asked in the same breath; the front app's hold is re-armed anyway. */
    private fun answer(
        holds: Map<String, Deadline>,
        seen: GraceObservation,
    ): Pair<Map<String, Deadline>, List<HoldChange>> =
        when {
            RESTORE_NOW in seen.requests ->
                emptyMap<String, Deadline>() to holds.keys.map { HoldChange.Ended(it, RESTORED_NOW) }
            ADD_MINUTE in seen.requests -> {
                val cap = seen.now + CAP_MS
                val extended = holds.mapValues { (_, deadline) -> deadline.extended(GraceMinutes.MS_PER_MINUTE, cap) }
                extended to
                    extended.filterKeys { it != seen.front }.map { (app, until) -> HoldChange.Extended(app, until) }
            }
            else -> holds to emptyList()
        }

    /** A listed app in front winds its hold back to a full grace; one with no grace holds nothing. */
    private fun arm(holds: Map<String, Deadline>, front: String, seen: GraceObservation): Map<String, Deadline> =
        when (val grace = seen.listed[front]) {
            null -> holds
            Off -> holds - front
            is For -> holds + (front to seen.now + grace.minutes.millis)
        }

    /** The grace of an app that just left the front, if it holds one. */
    private fun leaving(app: String, seen: GraceObservation): GraceMinutes? =
        when (val grace = seen.listed[app]) {
            null,
            Off -> null
            is For -> grace.minutes
        }

    private fun endOf(app: String, deadline: Deadline, seen: GraceObservation): HoldEnd? =
        when {
            app in seen.closed -> CLOSED_BY_USER
            app !in seen.listed -> UNLISTED
            deadline.hasPassed(seen.now) -> EXPIRED
            else -> null
        }

    /** The earliest deadline of a hold that is counting down; the front app's is renewed every pass instead. */
    fun wakeAt(state: GraceState): Deadline? = state.counting().values.minOrNull()

    fun notice(state: GraceState): HoldNotice? {
        val counting = state.counting().entries.sortedWith(compareBy({ it.value }, { it.key }))
        return counting.lastOrNull()?.let { last -> HoldNotice(counting.map { it.key }, last.value) }
    }

    /** The later end the same holds were given: only "+1 min" does that, and at the cap it gives none. */
    fun extendedTo(before: HoldNotice?, after: HoldNotice?): Deadline? {
        if (before == null || after == null) return null
        return after.endsAt.takeIf { after.apps == before.apps && it > before.endsAt }
    }

    private fun GraceState.counting(): Map<String, Deadline> = holds.filterKeys { it != front }
}
