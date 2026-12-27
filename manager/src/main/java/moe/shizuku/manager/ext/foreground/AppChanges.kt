package moe.shizuku.manager.ext.foreground

import moe.shizuku.manager.users.UserPackage

internal data class FrontApp(val app: UserPackage, val isHome: Boolean)

/** Null when no app is in front, such as on the lock screen. */
internal data class Front(val app: FrontApp?)

internal enum class Moment(val wire: String) {
    CHANGED("changed"),
    GRACE_ENDED("grace_ended"),
    GRACE_SKIPPED("grace_skipped"),
}

internal data class AppChange(val moment: Moment, val app: FrontApp?, val previous: FrontApp?)

/** What an extension listens for. */
internal sealed interface Listening {
    data object EveryApp : Listening

    /** [graceMs] is null when only the moment of leaving counts. */
    data class Named(val packages: Set<String>, val graceMs: Long?, val others: Others) : Listening
}

/** Whether an extension that hears of some apps is told the names of the rest. */
internal enum class Others {
    UNNAMED,
    NAMED,
}

/** How often the user has pressed each button of the notification. */
internal data class GraceAsks(val skips: Int = 0, val minutes: Int = 0)

internal data class Seen(val front: Front, val asks: GraceAsks)

/** [graces] has when each app that was left stops counting as just left; the one in front is never in it. */
internal data class Known(val front: FrontApp?, val graces: Map<FrontApp, Long>, val asks: GraceAsks) {
    companion object {
        val NOTHING = Known(front = null, graces = emptyMap(), asks = GraceAsks())
    }
}

internal data class KnownStep(val known: Known, val changes: List<AppChange>) {
    /** When to look again though nothing changed. */
    val wakeAtMs: Long?
        get() = known.graces.values.minOrNull()
}

internal const val GRACE_MS_MAX = 30 * 60_000L
private const val MS_PER_MINUTE = 60_000L

internal fun Known.after(seen: Seen, nowMs: Long, listening: Listening): KnownStep {
    val now = seen.front.app
    val isSkipped = seen.asks.skips != asks.skips
    val (over, running) = graces.entries.sortedBy { it.value }.partition { isSkipped || it.value <= nowMs }
    val ended = over.map { (left, endsAtMs) ->
        AppChange(if (endsAtMs <= nowMs) GRACE_ENDED else GRACE_SKIPPED, front, left)
    }
    val addedMs = (seen.asks.minutes - asks.minutes) * MS_PER_MINUTE
    val extended = running.associate { (left, endsAtMs) ->
        left to maxOf(endsAtMs, minOf(endsAtMs + addedMs, nowMs + GRACE_MS_MAX))
    }
    if (now == front) return KnownStep(Known(front, extended, seen.asks), ended.shownTo(listening))

    val isTold = now.isAmong(listening) || front.isAmong(listening)
    val moved = if (isTold) listOf(AppChange(CHANGED, now, front)) else emptyList()
    val graceMs = (listening as? Listening.Named)?.graceMs?.takeIf { front.isAmong(listening) }
    val left = if (front == null || graceMs == null) emptyMap() else mapOf(front to nowMs + graceMs)
    val counting = extended.filterKeys { it != now } + left
    return KnownStep(Known(now, counting, seen.asks), (ended + moved).shownTo(listening))
}

private fun List<AppChange>.shownTo(listening: Listening): List<AppChange> =
    if (listening is Listening.Named && listening.others == Others.UNNAMED) {
        map { change ->
            change.copy(
                app = change.app?.takeIf { it.isAmong(listening) },
                previous = change.previous?.takeIf { it.isAmong(listening) },
            )
        }
    } else this

private fun FrontApp?.isAmong(listening: Listening): Boolean =
    when (listening) {
        Listening.EveryApp -> true
        is Listening.Named -> this != null && app.packageName in listening.packages
    }
