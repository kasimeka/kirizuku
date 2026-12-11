package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TimedGrantsTest {

    private val elapsed = ElapsedMs(100_000L)
    private val wall = WallMs(1_700_000_000_000L)
    private val boot = BootId("boot-1")

    @Test
    fun `lease duration enforces positive and max bounds`() {
        assertNull(LeaseDurationMs.of(0L))
        assertNull(LeaseDurationMs.of(-1L))
        assertNull(LeaseDurationMs.of(MAX_LEASE_DURATION_MS + 1L))
        assertNotNull(LeaseDurationMs.of(1L))
        assertNotNull(LeaseDurationMs.of(MAX_LEASE_DURATION_MS))
    }

    @Test
    fun `lease expires on monotonic deadline even if wall clock rolls backwards`() {
        val duration = requireNotNull(LeaseDurationMs.of(5 * 60_000L))
        val lease = issueLease(elapsed, wall, boot, duration)

        val rolledBackWall = WallMs(wall.value - 3_600_000L)
        assertEquals(LeaseCheck.ACTIVE, checkLease(lease, ElapsedMs(elapsed.value + 60_000L), rolledBackWall, boot))
        assertEquals(
            LeaseCheck.EXPIRED,
            checkLease(lease, ElapsedMs(elapsed.value + 5 * 60_000L), rolledBackWall, boot),
        )
    }

    @Test
    fun `lease expires if wall clock jumps past display expiry`() {
        val duration = requireNotNull(LeaseDurationMs.of(5 * 60_000L))
        val lease = issueLease(elapsed, wall, boot, duration)

        assertEquals(
            LeaseCheck.EXPIRED,
            checkLease(lease, ElapsedMs(elapsed.value + 1_000L), WallMs(wall.value + 5 * 60_000L), boot),
        )
    }

    @Test
    fun `lease is invalidated on reboot`() {
        val duration = requireNotNull(LeaseDurationMs.of(60 * 60_000L))
        val lease = issueLease(elapsed, wall, boot, duration)
        val nextBoot = BootId("boot-2")

        assertEquals(LeaseCheck.EXPIRED, checkLease(lease, ElapsedMs(1_000L), WallMs(wall.value + 10_000L), nextBoot))
        assertNull(
            restoreLease(
                PersistedLease(lease.deadline.value, lease.displayExpiry.value, lease.bootId.value),
                nowElapsed = ElapsedMs(1_000L),
                nowWall = WallMs(wall.value + 10_000L),
                currentBootId = nextBoot,
            )
        )
    }

    @Test
    fun `restoreLease keeps an active same-boot lease`() {
        val duration = requireNotNull(LeaseDurationMs.of(10 * 60_000L))
        val lease = issueLease(elapsed, wall, boot, duration)
        val restored =
            restoreLease(
                PersistedLease(lease.deadline.value, lease.displayExpiry.value, lease.bootId.value),
                nowElapsed = ElapsedMs(elapsed.value + 60_000L),
                nowWall = WallMs(wall.value + 60_000L),
                currentBootId = boot,
            )
        assertEquals(lease, restored)
    }

    @Test
    fun `expiredLeaseUids and nextWakeupDelayMs select due uids and earliest delay`() {
        val fiveMin = requireNotNull(LeaseDurationMs.of(5 * 60_000L))
        val tenMin = requireNotNull(LeaseDurationMs.of(10 * 60_000L))
        val l1 = issueLease(elapsed, wall, boot, fiveMin)
        val l2 = issueLease(elapsed, wall, boot, tenMin)
        val map = mapOf(10001 to l1, 10002 to l2)

        assertEquals(emptyList<Int>(), expiredLeaseUids(map, ElapsedMs(elapsed.value + 60_000L), wall, boot))
        assertEquals(4 * 60_000L, nextWakeupDelayMs(map.values, ElapsedMs(elapsed.value + 60_000L)))
        assertEquals(listOf(10001), expiredLeaseUids(map, ElapsedMs(elapsed.value + 5 * 60_000L), wall, boot))
        assertNull(nextWakeupDelayMs(emptyList(), elapsed))
    }
}
