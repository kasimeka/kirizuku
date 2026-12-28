package moe.shizuku.manager.authorization

import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.server.MAX_LEASE_DURATION_MS
import rikka.shizuku.server.ServerConstants

private const val MINUTE_MS = 60_000L
private const val MINUTES_PER_HOUR = 60L
private const val HOURS_PER_DAY = 24L
private const val MAX_HOUR_OF_DAY = 23
private const val MAX_MINUTE_OF_HOUR = 59

/** The server refuses anything longer, so the picker offers no further date. */
internal val MAX_TEMPORARY_GRANT_DURATION = MAX_LEASE_DURATION_MS.milliseconds

sealed interface GrantLifetime {
    data object Permanent : GrantLifetime

    data class Timed(val duration: Duration) : GrantLifetime {
        init {
            require(duration.isPositive() && duration.isFinite() && duration <= MAX_TEMPORARY_GRANT_DURATION) {
                "Temporary grant duration must be positive and at most $MAX_TEMPORARY_GRANT_DURATION: $duration"
            }
        }
    }
}

/** A permission prompt waiting on an answer: the process that asked, and the code to answer it with. */
data class PromptReply(val pid: Int, val requestCode: Int)

/** The server's timed grants: issued here, enforced and expired by the server. */
object TemporaryGrants {

    /** No prompt waits for the grant: the server reads a pid of 0 or less so. */
    private const val NO_PROMPT = -1

    /** Issues a server-enforced timed grant, and answers [prompt] with it when one waits. */
    // A binder call rethrows whatever the server threw; false is the answer to any failure.
    @Suppress("TooGenericExceptionCaught")
    fun grant(uid: Int, lifetime: GrantLifetime.Timed, prompt: PromptReply?): Boolean {
        if (Shizuku.binder == null) return false
        return try {
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_SET_TEMPORARY_GRANT,
                {
                    writeInt(uid)
                    writeLong(lifetime.duration.inWholeMilliseconds)
                    writeInt(prompt?.pid ?: NO_PROMPT)
                    writeInt(prompt?.requestCode ?: NO_PROMPT)
                },
            ) { reply ->
                reply.readInt() == 1
            }
        } catch (e: Exception) {
            Log.event(ClientEvent(PERMISSION_RESULT_FAILED, error = ErrorClass.of(e)))
            false
        }
    }

    /** When each timed grant ends, by uid and in wall-clock time; null when the server could not be asked. */
    // A binder call rethrows whatever the server threw.
    @Suppress("TooGenericExceptionCaught")
    fun expiries(): Map<Int, Long>? {
        if (Shizuku.binder == null) return null
        return try {
            serverTransact(ServerConstants.BINDER_TRANSACTION_GET_TEMPORARY_GRANTS, {}) { reply ->
                val uids = reply.createIntArray() ?: IntArray(0)
                val expiries = reply.createLongArray() ?: LongArray(0)
                val count = minOf(uids.size, expiries.size)
                buildMap(count) {
                    for (i in 0 until count) {
                        put(uids[i], expiries[i])
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** Preset offered beside permanent and "Until…" choices. */
enum class TemporaryGrantPreset(val lifetime: GrantLifetime.Timed) {
    FIVE_MINUTES(GrantLifetime.Timed(5.minutes))
}

/** Wall-clock instant for [date] at [hourOfDay]:[minute] in [zone], or null when it is not after [nowMs]. */
internal fun expiryAt(
    nowMs: Long,
    date: LocalDate,
    hourOfDay: Int,
    minute: Int,
    zone: ZoneId = ZoneId.systemDefault(),
): Long? {
    require(hourOfDay in 0..MAX_HOUR_OF_DAY) { "Hour must be in 0..23: $hourOfDay" }
    require(minute in 0..MAX_MINUTE_OF_HOUR) { "Minute must be in 0..59: $minute" }
    return date.atTime(hourOfDay, minute).atZone(zone).toInstant().toEpochMilli().takeIf { it > nowMs }
}

sealed interface RemainingTime {
    data class Minutes(val value: Int) : RemainingTime {
        init {
            require(value > 0) { "Remaining minutes must be positive: $value" }
        }
    }

    data class Hours(val value: Int) : RemainingTime {
        init {
            require(value > 0) { "Remaining hours must be positive: $value" }
        }
    }

    data class Days(val value: Int) : RemainingTime {
        init {
            require(value > 0) { "Remaining days must be positive: $value" }
        }
    }
}

/**
 * Rounds up to whole minutes (hours above 59 min, days above 23 h) so a grant with seconds left does not read as
 * expired.
 */
internal fun remainingTime(expiryMs: Long, nowMs: Long): RemainingTime? {
    if (expiryMs <= nowMs) return null
    val leftMs = expiryMs - nowMs
    val wholeMinutes = leftMs / MINUTE_MS
    val minutes = if (leftMs % MINUTE_MS == 0L) wholeMinutes else wholeMinutes + 1L
    val wholeHours = minutes / MINUTES_PER_HOUR
    val hours = if (minutes % MINUTES_PER_HOUR == 0L) wholeHours else wholeHours + 1L
    return when {
        minutes < MINUTES_PER_HOUR -> RemainingTime.Minutes(minutes.toInt())
        wholeHours < HOURS_PER_DAY -> RemainingTime.Hours(hours.toInt())
        else -> {
            val wholeDays = hours / HOURS_PER_DAY
            val days = if (hours % HOURS_PER_DAY == 0L) wholeDays else wholeDays + 1L
            RemainingTime.Days(days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
    }
}
