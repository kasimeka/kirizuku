package moe.shizuku.manager.control

import java.security.MessageDigest

const val MAX_ALLOWED_CALLERS = 32
const val MAX_CALLS_PER_WINDOW = 10
const val QUOTA_WINDOW_MS = 60_000L
const val MAX_REPLAY_NONCES = 128
const val REPLAY_TTL_MS = 5 * 60_000L
const val MAX_NONCE_LENGTH = 128

private const val SHA256_HEX_LENGTH = 64

data class AllowedAutomationCaller(
    val packageName: String,
    val signerSha256: String,
) {
    init {
        require(isValidPackageName(packageName)) { "invalid package name: $packageName" }
        require(isValidSha256Hex(signerSha256)) { "signer SHA-256 must be 64 lowercase hex characters" }
    }
}

enum class AutomationDenyReason {
    DISABLED,
    EMPTY_ALLOWLIST,
    NO_MATCHING_PACKAGE,
    SIGNER_MISMATCH,
    RATE_LIMITED,
    REPLAYED_NONCE,
    INVALID_NONCE,
}

sealed interface AutomationAuthResult {
    data class Allowed(val packageName: String) : AutomationAuthResult

    data class Denied(val reason: AutomationDenyReason) : AutomationAuthResult
}

fun authorizeCaller(
    enabled: Boolean,
    packagesForUid: List<String>,
    callerSigners: Map<String, String>,
    allowlist: List<AllowedAutomationCaller>,
): AutomationAuthResult {
    if (!enabled) return AutomationAuthResult.Denied(AutomationDenyReason.DISABLED)
    if (allowlist.isEmpty()) return AutomationAuthResult.Denied(AutomationDenyReason.EMPTY_ALLOWLIST)
    if (packagesForUid.isEmpty()) return AutomationAuthResult.Denied(AutomationDenyReason.NO_MATCHING_PACKAGE)

    val uidPackages = packagesForUid.toSet()
    val candidates = allowlist.filter { it.packageName in uidPackages }
    if (candidates.isEmpty()) return AutomationAuthResult.Denied(AutomationDenyReason.NO_MATCHING_PACKAGE)

    for (entry in candidates) {
        val actual = callerSigners[entry.packageName] ?: continue
        if (!isValidSha256Hex(actual)) continue
        if (
            MessageDigest.isEqual(
                entry.signerSha256.toByteArray(Charsets.US_ASCII),
                actual.toByteArray(Charsets.US_ASCII),
            )
        ) {
            return AutomationAuthResult.Allowed(entry.packageName)
        }
    }
    return AutomationAuthResult.Denied(AutomationDenyReason.SIGNER_MISMATCH)
}

fun encodeAllowlist(callers: List<AllowedAutomationCaller>): String =
    callers.distinctBy { it.packageName }.take(MAX_ALLOWED_CALLERS).joinToString("\n") {
        "${it.packageName}:${it.signerSha256}"
    }

fun decodeAllowlist(raw: String?): List<AllowedAutomationCaller> {
    if (raw.isNullOrBlank()) return emptyList()
    val seen = LinkedHashSet<String>()
    val out = ArrayList<AllowedAutomationCaller>()
    for (line in raw.lineSequence()) {
        if (out.size >= MAX_ALLOWED_CALLERS) break
        val trimmed = line.trim()
        val sep = trimmed.indexOf(':')
        if (sep <= 0 || sep >= trimmed.lastIndex) continue
        val pkg = trimmed.substring(0, sep)
        val sha = trimmed.substring(sep + 1)
        if (!isValidPackageName(pkg) || !isValidSha256Hex(sha)) continue
        if (seen.add(pkg)) {
            out += AllowedAutomationCaller(pkg, sha)
        }
    }
    return out
}

fun computeSignerSha256(certs: List<ByteArray>): String? =
    when (certs.size) {
        0 -> null
        1 -> sha256Hex(certs[0])
        else -> {
            val combined = certs.map(::sha256Hex).sorted().joinToString(":")
            sha256Hex(combined.toByteArray(Charsets.UTF_8))
        }
    }

/** Bounded per-caller sliding-window rate limiter. */
class ControlRateLimiter(
    private val maxCallers: Int = MAX_ALLOWED_CALLERS,
    private val maxCallsPerWindow: Int = MAX_CALLS_PER_WINDOW,
    private val windowMs: Long = QUOTA_WINDOW_MS,
) {
    private val windows = LinkedHashMap<String, ArrayDeque<Long>>(maxCallers, 0.75f, true)

    @Synchronized
    fun tryAcquire(callerKey: String, nowElapsedMs: Long): Boolean {
        val queue = windows.getOrPut(callerKey) { ArrayDeque(maxCallsPerWindow) }
        val cutoff = nowElapsedMs - windowMs
        while (queue.isNotEmpty() && queue.first() <= cutoff) {
            queue.removeFirst()
        }
        if (queue.size >= maxCallsPerWindow) return false
        queue.addLast(nowElapsedMs)
        while (windows.size > maxCallers) {
            val oldest = windows.keys.firstOrNull() ?: break
            windows.remove(oldest)
        }
        return true
    }
}

/** Bounded nonce replay guard; optional nonces are validated and deduplicated for [ttlMs]. */
class ReplayGuard(
    private val maxEntries: Int = MAX_REPLAY_NONCES,
    private val ttlMs: Long = REPLAY_TTL_MS,
) {
    private val seen = LinkedHashMap<String, Long>(maxEntries, 0.75f, false)

    @Synchronized
    fun checkAndRecord(callerKey: String, nonce: String?, nowElapsedMs: Long): AutomationDenyReason? {
        if (nonce == null) return null
        if (nonce.isBlank() || nonce.length > MAX_NONCE_LENGTH) return AutomationDenyReason.INVALID_NONCE

        val cutoff = nowElapsedMs - ttlMs
        val iter = seen.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value <= cutoff) iter.remove() else break
        }

        val key = "$callerKey:$nonce"
        val prev = seen[key]
        if (prev != null && prev > cutoff) return AutomationDenyReason.REPLAYED_NONCE

        seen.remove(key)
        seen[key] = nowElapsedMs
        while (seen.size > maxEntries) {
            val oldest = seen.keys.firstOrNull() ?: break
            seen.remove(oldest)
        }
        return null
    }
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val chars = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return String(chars)
}

private fun isValidPackageName(pkg: String): Boolean =
    pkg.isNotEmpty() && pkg.none { it == ':' || it.isWhitespace() }

private fun isValidSha256Hex(raw: String): Boolean =
    raw.length == SHA256_HEX_LENGTH && raw.all { it in '0'..'9' || it in 'a'..'f' }
