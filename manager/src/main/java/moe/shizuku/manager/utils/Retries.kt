package moe.shizuku.manager.utils

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.delay

private val RETRY_PAUSE_MAX = 10.minutes

/**
 * Runs [attempt] again whenever it ends, until the caller is cancelled. The pause between two starts at [pauseMin] and
 * doubles up to [pauseMax], and starts over after an attempt that lasted at least that long.
 */
internal suspend fun retryForever(
    pauseMin: Duration,
    pauseMax: Duration = RETRY_PAUSE_MAX,
    attempt: suspend () -> Unit,
): Nothing {
    var pause = pauseMin
    while (true) {
        val begun = TimeSource.Monotonic.markNow()
        attempt()
        if (begun.elapsedNow() >= pauseMax) pause = pauseMin
        delay(pause)
        pause = minOf(pause * 2, pauseMax)
    }
}
