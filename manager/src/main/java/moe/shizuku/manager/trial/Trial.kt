package moe.shizuku.manager.trial

import moe.shizuku.manager.accesslog.Access
import moe.shizuku.manager.accesslog.CAMERA_STEP_MS
import moe.shizuku.manager.accesslog.Use
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserPackage

/** Which of an app op's two modes: one of all packages that share the app's uid, and one of the package itself. */
internal enum class ModeOf {
    UID,
    PACKAGE,
}

/** What an op was set to, in Android's own word for it, which a later version may add to. */
internal data class OpWas(val op: String, val of: ModeOf, val mode: String)

internal data class Tries(val count: Int, val lastAtMs: Long)

/** From when until when an app was blocked for a test. */
internal data class Blocked(val app: UserPackage, val times: LongRange)

/** An app that is blocked from everything of [Access] for a while, and what has to be put back after that. */
internal data class Trial(
    val owner: ExtensionId,
    val app: UserPackage,
    val startedAtMs: Long,
    /** The run of Shizuku that it began under, and ends with. */
    val serverRun: String,
    val internet: Internet,
    /** When nothing was left to put back; null while it goes on. */
    val endedAtMs: Long?,
    val before: Set<OpWas>,
    val tries: Map<Access, Tries>,
    /** When the apps of earlier ones were blocked. */
    val earlier: List<Blocked> = emptyList(),
) {
    val isOver: Boolean
        get() = endedAtMs != null

    /** Whether [use] was refused because of this. */
    fun caused(use: Use): Boolean {
        val fromMs = if (use.kind.access == Access.CAMERA) startedAtMs - CAMERA_STEP_MS else startedAtMs
        return use.kind.app == app && use.kind.isRefused && use.atMs in fromMs..(endedAtMs ?: Long.MAX_VALUE)
    }

    /** Whether [use] was refused because of this or of an earlier one. */
    fun explains(use: Use): Boolean =
        caused(use) || use.kind.isRefused && earlier.any { it.app == use.kind.app && use.atMs in it.times }

    /** What the next one has to know. */
    fun history(): List<Blocked> =
        (earlier + Blocked(app, startedAtMs - CAMERA_STEP_MS..(endedAtMs ?: startedAtMs))).takeLast(EARLIER_MAX)

    /** With what [uses] of the phone's latest look are new. Each look sees only the last time of each. */
    fun with(uses: List<Use>): Trial {
        val latest = uses.filter(::caused).groupBy { it.kind.access }.mapValues { (_, same) -> same.maxOf { it.atMs } }
        val newer = latest.filter { (access, atMs) -> atMs > (tries[access]?.lastAtMs ?: 0) }
        return copy(tries = tries + newer.mapValues { (access, atMs) -> Tries((tries[access]?.count ?: 0) + 1, atMs) })
    }
}

private const val EARLIER_MAX = 50

/** The ops that are blocked, each in the mode that decides about it. */
internal val BLOCKED_OPS: Map<String, ModeOf> =
    Access.entries
        .flatMap { access ->
            // No permission stands behind the clipboard, so Android looks at the package's own mode.
            access.ops.map { it to if (access == Access.CLIPBOARD) ModeOf.PACKAGE else ModeOf.UID }
        }
        .toMap()
