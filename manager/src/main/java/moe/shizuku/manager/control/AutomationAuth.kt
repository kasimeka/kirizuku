package moe.shizuku.manager.control

import rikka.shizuku.server.SignerCheck
import rikka.shizuku.server.SignerSha256
import rikka.shizuku.server.verifyPinnedSigner

const val MAX_ALLOWED_CALLERS = 32
const val MAX_CALLS_PER_WINDOW = 10
const val QUOTA_WINDOW_MS = 60_000L
const val MAX_REPLAY_NONCES = 128
const val REPLAY_TTL_MS = 5 * 60_000L
const val MAX_NONCE_LENGTH = 128

enum class ControlMethod(val wire: String) {
    START("start"),
    STOP("stop"),
    WATCHDOG_ENABLE("watchdog_enable"),
    WATCHDOG_DISABLE("watchdog_disable"),
    WATCHDOG_TOGGLE("watchdog_toggle"),
    WATCHDOG_STATUS("watchdog_status");

    companion object {
        fun fromWire(raw: String): ControlMethod? = entries.firstOrNull { it.wire == raw }
    }
}

data class AllowedAutomationCaller(
    val packageName: String,
    val signer: SignerSha256,
) {
    init {
        require(isValidPackageName(packageName)) { "invalid package name: $packageName" }
    }
}

enum class AutomationDenyReason(val wire: String) {
    UNAVAILABLE("unavailable"),
    DISABLED("disabled"),
    EMPTY_ALLOWLIST("empty_allowlist"),
    NO_MATCHING_PACKAGE("no_matching_package"),
    SIGNER_MISMATCH("signer_mismatch"),
    RATE_LIMITED("rate_limited"),
    REPLAYED_NONCE("replayed_nonce"),
    INVALID_NONCE("invalid_nonce"),
    UNKNOWN_METHOD("unknown_method"),
    HIDING_NOT_RESTORED("hiding_not_restored"),
}

sealed interface AutomationAuthResult {
    data class Allowed(val packageName: String) : AutomationAuthResult

    data class Denied(val reason: AutomationDenyReason) : AutomationAuthResult
}

fun authorizeCaller(
    enabled: Boolean,
    packagesForUid: List<String>,
    callerSigners: Map<String, SignerSha256>,
    allowlist: List<AllowedAutomationCaller>,
): AutomationAuthResult {
    if (!enabled) return AutomationAuthResult.Denied(AutomationDenyReason.DISABLED)
    if (allowlist.isEmpty()) return AutomationAuthResult.Denied(AutomationDenyReason.EMPTY_ALLOWLIST)
    if (packagesForUid.isEmpty()) return AutomationAuthResult.Denied(AutomationDenyReason.NO_MATCHING_PACKAGE)

    val uidPackages = packagesForUid.toSet()
    val candidates = allowlist.filter { it.packageName in uidPackages }
    val matched = candidates.firstOrNull {
        when (verifyPinnedSigner(it.signer, callerSigners[it.packageName])) {
            SignerCheck.Match -> true
            SignerCheck.MissingPinned,
            SignerCheck.MissingActual,
            is SignerCheck.Mismatch -> false
        }
    }
    return when {
        candidates.isEmpty() -> AutomationAuthResult.Denied(AutomationDenyReason.NO_MATCHING_PACKAGE)
        matched == null -> AutomationAuthResult.Denied(AutomationDenyReason.SIGNER_MISMATCH)
        else -> AutomationAuthResult.Allowed(matched.packageName)
    }
}

fun encodeAllowlist(callers: List<AllowedAutomationCaller>): String =
    callers
        .distinctBy { it.packageName }
        .take(MAX_ALLOWED_CALLERS)
        .joinToString("\n") {
            "${it.packageName}:${it.signer.hex}"
        }

fun decodeAllowlist(raw: String?): List<AllowedAutomationCaller> =
    raw.orEmpty()
        .lineSequence()
        .mapNotNull(::parseAllowedCaller)
        .distinctBy { it.packageName }
        .take(MAX_ALLOWED_CALLERS)
        .toList()

/** One `package:signer` line; null when either half is malformed. */
private fun parseAllowedCaller(line: String): AllowedAutomationCaller? {
    val trimmed = line.trim()
    val pkg = trimmed.substringBefore(':', missingDelimiterValue = "")
    val signer = SignerSha256.parseOrNull(trimmed.substringAfter(':', missingDelimiterValue = ""))
    return if (signer != null && isValidPackageName(pkg)) AllowedAutomationCaller(pkg, signer) else null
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

// Internal: a private one would need a synthetic accessor for AllowedAutomationCaller's init.
internal fun isValidPackageName(pkg: String): Boolean = pkg.isNotEmpty() && pkg.none { it == ':' || it.isWhitespace() }
