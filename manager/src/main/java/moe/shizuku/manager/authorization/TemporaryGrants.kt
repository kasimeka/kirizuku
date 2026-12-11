package moe.shizuku.manager.authorization

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ClientWhat.TEMPORARY_GRANT_ALARM_FAILED
import moe.shizuku.manager.log.ClientWhat.TEMPORARY_GRANT_REVOKE_FAILED
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.receiver.TemporaryGrantReceiver
import moe.shizuku.manager.utils.pendingBroadcast
import rikka.shizuku.Shizuku

private const val MINUTE_MS = 60_000L
private const val MINUTES_PER_HOUR = 60L
internal const val OVERDUE_RETRY_MS = 60_000L
private const val MAX_OVERDUE_RETRIES = 3
internal val MAX_TEMPORARY_GRANT_DURATION = 365.days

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

/** Presets offered under "Allow temporarily"; permanent and "Until…" are handled beside them. */
enum class TemporaryGrantPreset(val lifetime: GrantLifetime.Timed) {
    ONE_MINUTE(GrantLifetime.Timed(1.minutes)),
    FIVE_MINUTES(GrantLifetime.Timed(5.minutes)),
}

private const val MAX_HOUR_OF_DAY = 23
private const val MAX_MINUTE_OF_HOUR = 59

/**
 * Next wall-clock instant matching [hourOfDay]:[minute] in [zone], strictly after [nowMs].
 * If that time has already passed today (or equals the current minute), it rolls over to tomorrow.
 */
internal fun expiryAtTimeOfDay(
    nowMs: Long,
    hourOfDay: Int,
    minute: Int,
    zone: ZoneId = ZoneId.systemDefault(),
): Long {
    require(hourOfDay in 0..MAX_HOUR_OF_DAY) { "Hour must be in 0..23: $hourOfDay" }
    require(minute in 0..MAX_MINUTE_OF_HOUR) { "Minute must be in 0..59: $minute" }
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val today = now.withHour(hourOfDay).withMinute(minute).withSecond(0).withNano(0)
    val target = if (today.isAfter(now)) today else today.plusDays(1)
    return target.toInstant().toEpochMilli()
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
}

internal fun expiryAt(nowMs: Long, lifetime: GrantLifetime): Long? =
    when (lifetime) {
        GrantLifetime.Permanent -> null
        is GrantLifetime.Timed -> nowMs + lifetime.duration.inWholeMilliseconds
    }

/** A grant runs out at its expiry, not after it. */
internal fun expiredUids(expiries: Map<Int, Long>, nowMs: Long): List<Int> =
    expiries.filterValues { it <= nowMs }.keys.sorted()

/**
 * When a grant is already overdue and [retryWhenOverdue] is false (server stopped or retry budget spent), no wakeup
 * alarm is armed for it — [moe.shizuku.manager.utils.ShizukuStateMachine] sweeps it on next server start instead of
 * waking the device every minute indefinitely.
 */
internal fun planNextAlarm(expiries: Map<Int, Long>, nowMs: Long, retryWhenOverdue: Boolean): Long? {
    val earliest = expiries.values.minOrNull() ?: return null
    if (earliest > nowMs) return earliest
    if (retryWhenOverdue) return nowMs + OVERDUE_RETRY_MS
    return expiries.values.filter { it > nowMs }.minOrNull()
}

/** Rounds up to whole minutes (or hours above 59 min) so a grant with seconds left does not read as expired. */
internal fun remainingTime(expiryMs: Long, nowMs: Long): RemainingTime? {
    if (expiryMs <= nowMs) return null
    val leftMs = expiryMs - nowMs
    val wholeMinutes = leftMs / MINUTE_MS
    val minutes = if (leftMs % MINUTE_MS == 0L) wholeMinutes else wholeMinutes + 1L
    return if (minutes < MINUTES_PER_HOUR) {
        RemainingTime.Minutes(minutes.toInt())
    } else {
        val wholeHours = minutes / MINUTES_PER_HOUR
        val hours = if (minutes % MINUTES_PER_HOUR == 0L) wholeHours else wholeHours + 1L
        RemainingTime.Hours(hours.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}

/**
 * Manager-side temporary grants: the server stores a normal grant while this app tracks uid expiries in
 * device-protected storage and revokes them when time runs out. If the server is stopped at expiry, the record
 * stays until the next server start sweeps it.
 */
object TemporaryGrants {

    private const val PREFERENCES_NAME = "temporary_grants"
    private const val REQUEST_CODE = 9002

    private val lock = Any()
    private val overdueRetries = AtomicInteger(0)

    private fun preferences(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun expiries(context: Context): Map<Int, Long> = synchronized(lock) { readExpiriesLocked(context) }

    private fun readExpiriesLocked(context: Context): Map<Int, Long> =
        preferences(context).all.entries.mapNotNull { (key, value) ->
            val uid = key.toIntOrNull() ?: return@mapNotNull null
            val expiry = value as? Long ?: return@mapNotNull null
            uid to expiry
        }.toMap()

    fun record(context: Context, uid: Int, lifetime: GrantLifetime, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val expiry = expiryAt(nowMs, lifetime)
            preferences(context).edit {
                if (expiry == null) remove(uid.toString()) else putLong(uid.toString(), expiry)
            }
            scheduleNextLocked(context, nowMs = nowMs, retryWhenOverdue = false)
        }
    }

    fun clear(context: Context, uid: Int) {
        clearAll(context, listOf(uid))
    }

    fun clearAll(context: Context, uids: Collection<Int>) {
        if (uids.isEmpty()) return
        synchronized(lock) {
            preferences(context).edit {
                for (uid in uids) {
                    remove(uid.toString())
                }
            }
            scheduleNextLocked(context, nowMs = System.currentTimeMillis(), retryWhenOverdue = false)
        }
    }

    fun sweepExpired(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val expiredByUid =
            synchronized(lock) {
                val all = readExpiriesLocked(context)
                val uids = expiredUids(all, nowMs)
                if (uids.isEmpty()) {
                    overdueRetries.set(0)
                    scheduleNextLocked(context, nowMs = nowMs, retryWhenOverdue = false)
                    return 0
                }
                if (Shizuku.binder == null) {
                    scheduleNextLocked(context, nowMs = nowMs, retryWhenOverdue = false)
                    return 0
                }
                uids.associateWith { all.getValue(it) }
            }

        val revoked = mutableMapOf<Int, Long>()
        for ((uid, expiry) in expiredByUid) {
            runCatching { AuthorizationManager.revoke(uid) }
                .onSuccess { revoked[uid] = expiry }
                .onFailure { Log.event(ClientEvent(TEMPORARY_GRANT_REVOKE_FAILED, error = ErrorClass.of(it))) }
        }

        synchronized(lock) {
            val prefs = preferences(context)
            if (revoked.isNotEmpty()) {
                // Commit synchronously so a BroadcastReceiver finishing immediately cannot lose the write on kill,
                // and re-check the stored expiry so a concurrent re-grant for the same uid is not wiped.
                prefs.edit(commit = true) {
                    for ((uid, sweptExpiry) in revoked) {
                        val key = uid.toString()
                        if (prefs.contains(key) && runCatching { prefs.getLong(key, 0L) }.getOrNull() == sweptExpiry) {
                            remove(key)
                        }
                    }
                }
            }

            val allRevoked = revoked.size == expiredByUid.size
            val allowRetry =
                if (allRevoked) {
                    overdueRetries.set(0)
                    false
                } else {
                    overdueRetries.incrementAndGet() <= MAX_OVERDUE_RETRIES
                }
            scheduleNextLocked(context, nowMs = nowMs, retryWhenOverdue = allowRetry)
        }
        return revoked.size
    }

    fun scheduleNext(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        retryWhenOverdue: Boolean = false,
    ) {
        synchronized(lock) { scheduleNextLocked(context, nowMs, retryWhenOverdue) }
    }

    private fun scheduleNextLocked(context: Context, nowMs: Long, retryWhenOverdue: Boolean) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = context.pendingBroadcast(REQUEST_CODE, Intent(context, TemporaryGrantReceiver::class.java))
        val fireAt = planNextAlarm(readExpiriesLocked(context), nowMs, retryWhenOverdue)
        if (fireAt == null) {
            manager.cancel(pending)
            return
        }
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
            }
        } catch (_: SecurityException) {
            // Exact-alarm access can be withdrawn between the check and the call; fall back to inexact.
            runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending) }
                .onFailure { Log.event(ClientEvent(TEMPORARY_GRANT_ALARM_FAILED, error = ErrorClass.of(it))) }
        }
    }
}
