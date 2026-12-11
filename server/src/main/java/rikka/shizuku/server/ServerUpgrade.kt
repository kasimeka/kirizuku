package rikka.shizuku.server

const val MAX_UPGRADE_ATTEMPTS = 3

private const val SETSID_BIN = "/system/bin/setsid"
private val UPGRADE_SETTLE_DELAYS_MS = longArrayOf(50L, 150L, 400L, 1000L)

@JvmInline value class ApkPath(val value: String)

@JvmInline value class StarterPath(val value: String)

data class UpgradeCheck(
    val runningApk: ApkPath,
    val installedApk: ApkPath,
    val starter: StarterPath,
    val starterExecutable: Boolean,
    val attempts: Int,
)

sealed interface UpgradeDecision {
    data object AlreadyCurrent : UpgradeDecision

    data class Relaunch(val apk: ApkPath, val starter: StarterPath) : UpgradeDecision

    data object MissingStarter : UpgradeDecision

    data object BudgetExhausted : UpgradeDecision
}

fun decideServerUpgrade(check: UpgradeCheck): UpgradeDecision =
    when {
        check.runningApk == check.installedApk -> UpgradeDecision.AlreadyCurrent
        check.attempts >= MAX_UPGRADE_ATTEMPTS -> UpgradeDecision.BudgetExhausted
        !check.starterExecutable -> UpgradeDecision.MissingStarter
        else -> UpgradeDecision.Relaunch(check.installedApk, check.starter)
    }

/** Runs the new APK's starter in its own session so it survives killing this server process. */
fun upgradeCommand(plan: UpgradeDecision.Relaunch): List<String> =
    listOf(SETSID_BIN, plan.starter.value, "--apk=${plan.apk.value}")

/** Short bounded backoff while PackageManager finishes committing the replacement APK. */
fun nextUpgradeSettleDelayMs(retryIndex: Int): Long? = UPGRADE_SETTLE_DELAYS_MS.getOrNull(retryIndex)
