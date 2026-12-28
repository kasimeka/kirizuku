package moe.shizuku.manager.utils

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetriesTest {
    private fun attemptsInASecond(pauseMax: Duration, attempt: suspend () -> Unit): Int = runBlocking {
        var attempts = 0
        val _ =
            withTimeoutOrNull(1.seconds) {
                retryForever(10.milliseconds, pauseMax) {
                    attempts += 1
                    attempt()
                }
            }
        attempts
    }

    @Test
    fun `what keeps failing is tried less and less often`() {
        val attempts = attemptsInASecond(pauseMax = 1.hours) {}
        assertTrue("$attempts", attempts in 2..7)
    }

    @Test
    fun `the pauses start over after an attempt that lasted`() {
        val failing = attemptsInASecond(pauseMax = 200.milliseconds) { delay(100) }
        val lasting = attemptsInASecond(pauseMax = 50.milliseconds) { delay(100) }
        assertTrue("$lasting lasting, $failing failing", lasting > failing)
    }
}
