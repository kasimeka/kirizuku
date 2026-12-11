package moe.shizuku.manager.authorization

import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TemporaryGrantsTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `each timed lifetime expires that long after the grant`() {
        assertEquals(now + 60_000L, expiryAt(now, GrantLifetime.Timed(1.minutes)))
        assertEquals(now + 10 * 60_000L, expiryAt(now, GrantLifetime.Timed(10.minutes)))
        assertEquals(now + 60 * 60_000L, expiryAt(now, GrantLifetime.Timed(1.hours)))
        assertEquals(now + 24 * 60 * 60_000L, expiryAt(now, GrantLifetime.Timed(1.days)))
    }

    @Test
    fun `timed lifetime rejects zero, negative, infinite, and over-max durations`() {
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(Duration.ZERO) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed((-1).minutes) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(Duration.INFINITE) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(366.days) }
    }

    @Test
    fun `remaining time rejects non-positive values`() {
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Minutes(0) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Minutes(-1) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Hours(0) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Hours(-5) }
    }

    @Test
    fun `a permanent grant has no expiry`() {
        assertNull(expiryAt(now, GrantLifetime.Permanent))
    }

    @Test
    fun `a grant is expired at its expiry, not only after it`() {
        val expiries = mapOf(10001 to now - 1, 10002 to now, 10003 to now + 1)
        assertEquals(listOf(10001, 10002), expiredUids(expiries, now))
    }

    @Test
    fun `no expiries means nothing to revoke and no alarm owed`() {
        assertEquals(emptyList<Int>(), expiredUids(emptyMap(), now))
        assertNull(planNextAlarm(emptyMap(), now, retryWhenOverdue = false))
    }

    @Test
    fun `the next alarm is the earliest future expiry`() {
        val expiries = mapOf(10001 to now + 3_600_000L, 10002 to now + 600_000L)
        assertEquals(now + 600_000L, planNextAlarm(expiries, now, retryWhenOverdue = false))
    }

    @Test
    fun `overdue grants do not schedule a wakeup loop when retries are off`() {
        assertNull(planNextAlarm(mapOf(10001 to now - 1_000L), now, retryWhenOverdue = false))
        assertEquals(
            now + 600_000L,
            planNextAlarm(mapOf(10001 to now - 1_000L, 10002 to now + 600_000L), now, retryWhenOverdue = false),
        )
        assertEquals(
            now + OVERDUE_RETRY_MS,
            planNextAlarm(mapOf(10001 to now - 1_000L), now, retryWhenOverdue = true),
        )
    }

    @Test
    fun `expiry at time of day picks today when still ahead and tomorrow when passed`() {
        val zone = ZoneOffset.UTC
        val base = ZonedDateTime.of(2026, 12, 11, 14, 30, 0, 0, zone)
        val baseMs = base.toInstant().toEpochMilli()

        assertEquals(
            ZonedDateTime.of(2026, 12, 11, 15, 0, 0, 0, zone).toInstant().toEpochMilli(),
            expiryAtTimeOfDay(baseMs, 15, 0, zone),
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 12, 14, 30, 0, 0, zone).toInstant().toEpochMilli(),
            expiryAtTimeOfDay(baseMs, 14, 30, zone),
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 12, 9, 15, 0, 0, zone).toInstant().toEpochMilli(),
            expiryAtTimeOfDay(baseMs, 9, 15, zone),
        )
    }

    @Test
    fun `remaining time rounds up and returns null once expired`() {
        assertEquals(RemainingTime.Minutes(1), remainingTime(now + 1_000L, now))
        assertEquals(RemainingTime.Minutes(10), remainingTime(now + 10 * 60_000L, now))
        assertEquals(RemainingTime.Minutes(59), remainingTime(now + 59 * 60_000L, now))
        assertEquals(RemainingTime.Hours(1), remainingTime(now + 60 * 60_000L, now))
        assertEquals(RemainingTime.Hours(2), remainingTime(now + 61 * 60_000L, now))
        assertNull(remainingTime(now, now))
        assertNull(remainingTime(now - 60_000L, now))
    }
}
