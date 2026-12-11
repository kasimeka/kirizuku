package moe.shizuku.manager.authorization

import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TemporaryGrantsTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `timed lifetime rejects zero, negative, infinite, and over-max durations`() {
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(Duration.ZERO) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed((-1).minutes) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(Duration.INFINITE) }
        assertThrows(IllegalArgumentException::class.java) { GrantLifetime.Timed(25.hours) }
    }

    @Test
    fun `timed lifetime accepts up to 24 hours`() {
        assertEquals(24.hours, GrantLifetime.Timed(24.hours).duration)
    }

    @Test
    fun `remaining time rejects non-positive values`() {
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Minutes(0) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Minutes(-1) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Hours(0) }
        assertThrows(IllegalArgumentException::class.java) { RemainingTime.Hours(-5) }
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
