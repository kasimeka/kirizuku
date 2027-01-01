package rikka.shizuku.server

import java.util.zip.ZipFile

const val MAX_UPGRADE_ATTEMPTS = 3
const val SERVER_HASH_ASSET = "assets/server.sha256"

private const val SETSID_BIN = "/system/bin/setsid"
private val UPGRADE_SETTLE_DELAYS_MS = longArrayOf(50L, 150L, 400L, 1000L)

/** How long the old server gives its replacement before it ends itself. */
const val UPGRADE_SELF_EXIT_MS = 5000L

/** The longest that an old server answers after it saw the update, when its replacement never comes up. */
val UPGRADE_END_MS_MAX = UPGRADE_SETTLE_DELAYS_MS.sum() + UPGRADE_SELF_EXIT_MS

@JvmInline value class ApkPath(val value: String)

@JvmInline value class StarterPath(val value: String)

@JvmInline value class ServerHash(val value: String)

data class UpgradeCheck(
    val runningApk: ApkPath,
    val installedApk: ApkPath,
    val starter: StarterPath,
    val starterExecutable: Boolean,
    /** Whether the installed manager was shown to have the signer that the server started with. */
    val isGenuine: Boolean,
    val attempts: Int,
)

sealed interface UpgradeDecision {
    data object AlreadyCurrent : UpgradeDecision

    data class Relaunch(val apk: ApkPath, val starter: StarterPath) : UpgradeDecision

    data object MissingStarter : UpgradeDecision

    data object Unverified : UpgradeDecision

    data object BudgetExhausted : UpgradeDecision
}

enum class FallbackAction {
    /** Server code changed or hash is unreadable: exit fail-closed so the manager restarts with the new server. */
    EXIT_OUTDATED,

    /** Server code is identical: keep running and re-attach to the upgraded manager without a slow restart. */
    KEEP_RUNNING,
}

fun decideServerUpgrade(check: UpgradeCheck): UpgradeDecision =
    when {
        check.runningApk == check.installedApk -> UpgradeDecision.AlreadyCurrent
        !check.isGenuine -> UpgradeDecision.Unverified
        check.attempts >= MAX_UPGRADE_ATTEMPTS -> UpgradeDecision.BudgetExhausted
        !check.starterExecutable -> UpgradeDecision.MissingStarter
        else -> UpgradeDecision.Relaunch(check.installedApk, check.starter)
    }

/** Only used if cheap live replacement fails; a matching server hash avoids a disruptive fallback restart. */
fun decideUpgradeFallback(runningHash: ServerHash, installedHash: ServerHash?): FallbackAction =
    if (runningHash.value.isNotEmpty() && installedHash != null && runningHash == installedHash) {
        FallbackAction.KEEP_RUNNING
    } else {
        FallbackAction.EXIT_OUTDATED
    }

/**
 * Runs the new APK's starter in its own session so it survives killing this server process. One whose root powers were
 * dropped says so, for its replacement to know as well.
 */
fun upgradeCommand(plan: UpgradeDecision.Relaunch, power: ServerPower): List<String> =
    listOf(SETSID_BIN, plan.starter.value, "--apk=${plan.apk.value}") +
        listOf("--drop").filter { power == ServerPower.ROOT_DROPPED }

/** Short bounded backoff while PackageManager finishes committing the replacement APK. */
fun nextUpgradeSettleDelayMs(retryIndex: Int): Long? = UPGRADE_SETTLE_DELAYS_MS.getOrNull(retryIndex)

/**
 * Where the manager's APK is, once [isGenuine] said so of what is [installed]; null when it did not say so in the time
 * that an update takes to settle.
 */
tailrec fun genuineApk(
    installed: () -> ApkPath?,
    isGenuine: () -> Boolean,
    pause: (Long) -> Unit,
    attempt: Int = 0,
): ApkPath? {
    val apk = installed()
    if (apk != null && isGenuine()) return apk
    pause(nextUpgradeSettleDelayMs(attempt) ?: return null)
    return genuineApk(installed, isGenuine, pause, attempt + 1)
}

/** Reads the server content hash from an installed APK; null on any error (callers treat null as changed). */
fun readServerHashFromApk(apk: ApkPath): ServerHash? =
    runCatching {
            ZipFile(apk.value).use { zip ->
                val entry = zip.getEntry(SERVER_HASH_ASSET) ?: return null
                zip.getInputStream(entry).bufferedReader().use { it.readText().trim() }
            }
        }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?.let(::ServerHash)
