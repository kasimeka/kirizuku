package rikka.shizuku.server

import java.io.File

const val MAX_LEASE_DURATION_MS = 24L * 60 * 60 * 1000L
const val MAX_ACTIVE_LEASES = 256

/** Monotonic milliseconds since boot (`SystemClock.elapsedRealtime`); advances during deep sleep, cannot roll back. */
@JvmInline value class ElapsedMs(val value: Long)

/** Wall-clock epoch milliseconds (`System.currentTimeMillis`); display-only and forward-expiry bound. */
@JvmInline value class WallMs(val value: Long)

/** Per-boot kernel UUID (`/proc/sys/kernel/random/boot_id`); changes on every reboot. */
@JvmInline value class BootId(val value: String)

@JvmInline
value class LeaseDurationMs private constructor(val value: Long) {
    companion object {
        fun of(ms: Long): LeaseDurationMs? =
            if (ms in 1L..MAX_LEASE_DURATION_MS) LeaseDurationMs(ms) else null
    }
}

/**
 * A time-bounded grant anchored to both monotonic boot time and wall clock, bound to [bootId].
 * Rolling the system clock backwards cannot extend [deadline], and a reboot invalidates the lease.
 */
data class TimedLease(
    val deadline: ElapsedMs,
    val displayExpiry: WallMs,
    val bootId: BootId,
)

enum class LeaseCheck {
    ACTIVE,
    EXPIRED,
}

data class PersistedLease(
    val deadlineElapsedMs: Long,
    val expiresAtWallMs: Long,
    val bootId: String,
)

fun readKernelBootId(): BootId =
    BootId(runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrDefault(""))

fun issueLease(
    nowElapsed: ElapsedMs,
    nowWall: WallMs,
    bootId: BootId,
    duration: LeaseDurationMs,
): TimedLease =
    TimedLease(
        deadline = ElapsedMs(nowElapsed.value + duration.value),
        displayExpiry = WallMs(nowWall.value + duration.value),
        bootId = bootId,
    )

fun checkLease(
    lease: TimedLease,
    nowElapsed: ElapsedMs,
    nowWall: WallMs,
    bootId: BootId,
): LeaseCheck =
    if (
        bootId.value.isNotEmpty() &&
            lease.bootId == bootId &&
            nowElapsed.value < lease.deadline.value &&
            nowWall.value < lease.displayExpiry.value
    ) {
        LeaseCheck.ACTIVE
    } else {
        LeaseCheck.EXPIRED
    }

fun restoreLease(
    persisted: PersistedLease,
    nowElapsed: ElapsedMs,
    nowWall: WallMs,
    currentBootId: BootId,
): TimedLease? {
    val lease =
        TimedLease(
            deadline = ElapsedMs(persisted.deadlineElapsedMs),
            displayExpiry = WallMs(persisted.expiresAtWallMs),
            bootId = BootId(persisted.bootId),
        )
    return if (checkLease(lease, nowElapsed, nowWall, currentBootId) == LeaseCheck.ACTIVE) lease else null
}

fun expiredLeaseUids(
    leases: Map<Int, TimedLease>,
    nowElapsed: ElapsedMs,
    nowWall: WallMs,
    bootId: BootId,
): List<Int> =
    leases
        .filterValues { checkLease(it, nowElapsed, nowWall, bootId) == LeaseCheck.EXPIRED }
        .keys
        .sorted()

/** Delay until the earliest active lease expires, or null when no leases are active. */
fun nextWakeupDelayMs(leases: Collection<TimedLease>, nowElapsed: ElapsedMs): Long? {
    val earliest = leases.minOfOrNull { it.deadline.value } ?: return null
    return (earliest - nowElapsed.value).coerceAtLeast(0L)
}
