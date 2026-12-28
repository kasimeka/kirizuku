package moe.shizuku.manager.start

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule behind the end of the no-network retry loop (issue #302).
 *
 * Without it every attempt spent its full forced window - two minutes of settings writes, a hotspot and a discovery
 * search - and WorkManager queued another one behind it, indefinitely.
 */
class StartRetryRuleTest {

    @Test
    fun `a start that waits for Wi-Fi keeps retrying`() {
        assertTrue(StartRetryRule.shouldRetry(waitsForWifi = true, attemptsMade = 1))
        assertTrue(StartRetryRule.shouldRetry(waitsForWifi = true, attemptsMade = 20))
    }

    @Test
    fun `any other start gets three attempts and then stops`() {
        assertTrue(StartRetryRule.shouldRetry(waitsForWifi = false, attemptsMade = 1))
        assertTrue(StartRetryRule.shouldRetry(waitsForWifi = false, attemptsMade = 2))
        assertFalse(StartRetryRule.shouldRetry(waitsForWifi = false, attemptsMade = 3))
        assertFalse(StartRetryRule.shouldRetry(waitsForWifi = false, attemptsMade = 4))
    }
}
