package moe.shizuku.manager.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.SignerSha256

class AutomationAuthTest {

    private val signerA = SignerSha256("a".repeat(64))
    private val signerB = SignerSha256("b".repeat(64))
    private val allowlist = listOf(AllowedAutomationCaller("net.dinglisch.android.taskerm", signerA))

    @Test
    fun `denies when disabled or allowlist is empty`() {
        assertEquals(
            AutomationAuthResult.Denied(AutomationDenyReason.DISABLED),
            authorizeCaller(
                enabled = false,
                packagesForUid = listOf("net.dinglisch.android.taskerm"),
                callerSigners = mapOf("net.dinglisch.android.taskerm" to signerA),
                allowlist = allowlist,
            ),
        )
        assertEquals(
            AutomationAuthResult.Denied(AutomationDenyReason.EMPTY_ALLOWLIST),
            authorizeCaller(
                enabled = true,
                packagesForUid = listOf("net.dinglisch.android.taskerm"),
                callerSigners = mapOf("net.dinglisch.android.taskerm" to signerA),
                allowlist = emptyList(),
            ),
        )
    }

    @Test
    fun `allows matching package and pinned signer and rejects wrong signer or unknown package`() {
        assertEquals(
            AutomationAuthResult.Allowed("net.dinglisch.android.taskerm"),
            authorizeCaller(
                enabled = true,
                packagesForUid = listOf("com.other.shared", "net.dinglisch.android.taskerm"),
                callerSigners = mapOf("net.dinglisch.android.taskerm" to signerA),
                allowlist = allowlist,
            ),
        )
        assertEquals(
            AutomationAuthResult.Denied(AutomationDenyReason.SIGNER_MISMATCH),
            authorizeCaller(
                enabled = true,
                packagesForUid = listOf("net.dinglisch.android.taskerm"),
                callerSigners = mapOf("net.dinglisch.android.taskerm" to signerB),
                allowlist = allowlist,
            ),
        )
        assertEquals(
            AutomationAuthResult.Denied(AutomationDenyReason.NO_MATCHING_PACKAGE),
            authorizeCaller(
                enabled = true,
                packagesForUid = listOf("com.evil.caller"),
                callerSigners = mapOf("com.evil.caller" to signerA),
                allowlist = allowlist,
            ),
        )
    }

    @Test
    fun `encode and decode allowlist enforces cap and drops malformed entries`() {
        val raw =
            buildString {
                appendLine("bad_line")
                appendLine("com.bad.sha:nothex")
                for (i in 0 until MAX_ALLOWED_CALLERS + 5) {
                    appendLine("com.pkg.n$i:${signerA.hex}")
                }
            }
        val decoded = decodeAllowlist(raw)
        assertEquals(MAX_ALLOWED_CALLERS, decoded.size)
        assertEquals(decoded, decodeAllowlist(encodeAllowlist(decoded)))
    }

    @Test
    fun `rate limiter enforces per-caller window quota and recovers after window`() {
        val limiter = ControlRateLimiter(maxCallers = 4, maxCallsPerWindow = 2, windowMs = 1_000L)
        assertTrue(limiter.tryAcquire("pkg.a", 100L))
        assertTrue(limiter.tryAcquire("pkg.a", 200L))
        assertFalse(limiter.tryAcquire("pkg.a", 300L))
        assertTrue(limiter.tryAcquire("pkg.b", 300L))
        assertTrue(limiter.tryAcquire("pkg.a", 1_101L))
    }

    @Test
    fun `replay guard rejects duplicates and invalid nonces, expires after ttl, and evicts oldest at cap`() {
        val guard = ReplayGuard(maxEntries = 2, ttlMs = 1_000L)
        assertNull(guard.checkAndRecord("pkg.a", null, 100L))
        assertEquals(AutomationDenyReason.INVALID_NONCE, guard.checkAndRecord("pkg.a", "   ", 100L))
        assertEquals(
            AutomationDenyReason.INVALID_NONCE,
            guard.checkAndRecord("pkg.a", "x".repeat(MAX_NONCE_LENGTH + 1), 100L),
        )
        assertNull(guard.checkAndRecord("pkg.a", "n1", 100L))
        assertEquals(AutomationDenyReason.REPLAYED_NONCE, guard.checkAndRecord("pkg.a", "n1", 500L))
        assertNull(guard.checkAndRecord("pkg.a", "n2", 500L))
        // Inserting a third entry evicts oldest ("n1"), while "n2" remains tracked.
        assertNull(guard.checkAndRecord("pkg.a", "n3", 600L))
        assertEquals(AutomationDenyReason.REPLAYED_NONCE, guard.checkAndRecord("pkg.a", "n2", 700L))
        assertNull(guard.checkAndRecord("pkg.a", "n1", 700L))
        // After TTL, all prior nonces expire.
        assertNull(guard.checkAndRecord("pkg.a", "n3", 1_700L))
    }

    @Test
    fun `ControlMethod parses known wire names and rejects unknown ones`() {
        assertEquals(ControlMethod.START, ControlMethod.fromWire("start"))
        assertEquals(ControlMethod.WATCHDOG_STATUS, ControlMethod.fromWire("watchdog_status"))
        assertNull(ControlMethod.fromWire("unknown"))
    }
}
