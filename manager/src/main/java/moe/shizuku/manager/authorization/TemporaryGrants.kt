package moe.shizuku.manager.authorization

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.StringRes
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import moe.shizuku.manager.R
import moe.shizuku.manager.receiver.TemporaryGrantReceiver
import moe.shizuku.manager.utils.pendingBroadcast
import rikka.shizuku.Shizuku

sealed interface GrantLifetime {
    data object Permanent : GrantLifetime

    data class Timed(val duration: Duration) : GrantLifetime
}

/** Single canonical list of grant duration options shared by the permission dialog and Apps screen. */
enum class GrantChoice(val lifetime: GrantLifetime, @param:StringRes val labelRes: Int) {
    ONE_MINUTE(GrantLifetime.Timed(1.minutes), R.string.grant_duration_1_minute),
    TEN_MINUTES(GrantLifetime.Timed(10.minutes), R.string.grant_duration_10_minutes),
    ONE_HOUR(GrantLifetime.Timed(1.hours), R.string.grant_duration_1_hour),
    ONE_DAY(GrantLifetime.Timed(1.days), R.string.grant_duration_1_day),
    PERMANENT(GrantLifetime.Permanent, R.string.grant_dialog_button_allow_always),
}

sealed interface RemainingTime {
    data class Minutes(val value: Int) : RemainingTime

    data class Hours(val value: Int) : RemainingTime
}

private const val MINUTE_MS = 60_000L
private const val MINUTES_PER_HOUR = 60L
internal const val OVERDUE_RETRY_MS = 60_000L
private const val MAX_OVERDUE_RETRIES = 3

/** When a grant given at [nowMs] runs out, or null for a permanent grant. */
internal fun expiryAt(nowMs: Long, lifetime: GrantLifetime): Long? =
    when (lifetime) {
        GrantLifetime.Permanent -> null
        is GrantLifetime.Timed -> nowMs + lifetime.duration.inWholeMilliseconds
    }

/** The uids whose temporary grant has run out by [nowMs]; a grant runs out at its expiry, not after it. */
internal fun expiredUids(expiries: Map<Int, Long>, nowMs: Long): List<Int> =
    expiries.filterValues { it <= nowMs }.keys.sorted()

/**
 * Next wall-clock time an expiry alarm should fire, or null when no alarm is owed.
 *
 * When a grant is already overdue and [retryWhenOverdue] is false (server stopped or retry budget spent), no wakeup
 * alarm is armed for the overdue grant — [moe.shizuku.manager.utils.ShizukuStateMachine] sweeps it on next server
 * start instead of waking the device every minute indefinitely.
 */
internal fun planNextAlarm(expiries: Map<Int, Long>, nowMs: Long, retryWhenOverdue: Boolean): Long? {
    val earliest = expiries.values.minOrNull() ?: return null
    if (earliest > nowMs) return earliest
    if (retryWhenOverdue) return nowMs + OVERDUE_RETRY_MS
    return expiries.values.filter { it > nowMs }.minOrNull()
}

/** Remaining lifetime rounded up to whole minutes (or hours above 59 min), or null once expired. */
internal fun remainingTime(expiryMs: Long, nowMs: Long): RemainingTime? {
    val leftMs = expiryMs - nowMs
    if (leftMs <= 0L) return null
    val minutes = (leftMs + MINUTE_MS - 1L) / MINUTE_MS
    return if (minutes < MINUTES_PER_HOUR) {
        RemainingTime.Minutes(minutes.toInt())
    } else {
        RemainingTime.Hours(((minutes + MINUTES_PER_HOUR - 1L) / MINUTES_PER_HOUR).toInt())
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

    private val overdueRetries = AtomicInteger(0)

    private fun preferences(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun expiries(context: Context): Map<Int, Long> =
        preferences(context).all.entries.mapNotNull { (key, value) ->
            val uid = key.toIntOrNull() ?: return@mapNotNull null
            val expiry = value as? Long ?: return@mapNotNull null
            uid to expiry
        }.toMap()

    fun expiryFor(context: Context, uid: Int): Long? {
        val prefs = preferences(context)
        val key = uid.toString()
        if (!prefs.contains(key)) return null
        return runCatching { prefs.getLong(key, 0L) }.getOrNull()
    }

    fun record(context: Context, uid: Int, lifetime: GrantLifetime, nowMs: Long = System.currentTimeMillis()) {
        val expiry = expiryAt(nowMs, lifetime)
        preferences(context).edit().apply {
            if (expiry == null) remove(uid.toString()) else putLong(uid.toString(), expiry)
        }.apply()
        overdueRetries.set(0)
        scheduleNext(context)
    }

    fun clear(context: Context, uid: Int) {
        preferences(context).edit().remove(uid.toString()).apply()
        scheduleNext(context)
    }

    /**
     * Revokes every expired grant, updates stored records, and re-arms the next alarm. Returns the number revoked.
     */
    fun sweepExpired(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val expired = expiredUids(expiries(context), nowMs)
        if (expired.isEmpty()) {
            overdueRetries.set(0)
            scheduleNext(context, nowMs = nowMs)
            return 0
        }
        if (Shizuku.binder == null) {
            // Server is down: keep records for next server start and do not wake the CPU in a loop.
            scheduleNext(context, nowMs = nowMs, retryWhenOverdue = false)
            return 0
        }

        var revoked = 0
        val editor = preferences(context).edit()
        for (uid in expired) {
            if (runCatching { AuthorizationManager.revoke(uid) }.isSuccess) {
                editor.remove(uid.toString())
                revoked++
            }
        }
        editor.apply()

        val allRevoked = revoked == expired.size
        val allowRetry =
            if (allRevoked) {
                overdueRetries.set(0)
                false
            } else {
                overdueRetries.incrementAndGet() <= MAX_OVERDUE_RETRIES
            }
        scheduleNext(context, nowMs = nowMs, retryWhenOverdue = allowRetry)
        return revoked
    }

    fun scheduleNext(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        retryWhenOverdue: Boolean = false,
    ) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = context.pendingBroadcast(REQUEST_CODE, Intent(context, TemporaryGrantReceiver::class.java))
        val fireAt = planNextAlarm(expiries(context), nowMs, retryWhenOverdue)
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
            val _ = runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending) }
        }
    }
}
