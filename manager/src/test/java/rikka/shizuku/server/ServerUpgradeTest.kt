package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerUpgradeTest {

    private val oldApk = ApkPath("/data/app/~~old/moe.shizuku.privileged.api-1/base.apk")
    private val newApk = ApkPath("/data/app/~~new/moe.shizuku.privileged.api-2/base.apk")
    private val newStarter = StarterPath("/data/app/~~new/moe.shizuku.privileged.api-2/lib/arm64/libshizuku.so")

    @Test
    fun `same apk path does not relaunch`() {
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = oldApk,
                    installedApk = oldApk,
                    starter = newStarter,
                    starterExecutable = true,
                    isGenuine = true,
                    attempts = 0,
                )
            )
        assertEquals(UpgradeDecision.AlreadyCurrent, decision)
    }

    @Test
    fun `changed apk with executable starter relaunches`() {
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = oldApk,
                    installedApk = newApk,
                    starter = newStarter,
                    starterExecutable = true,
                    isGenuine = true,
                    attempts = 0,
                )
            )
        assertEquals(UpgradeDecision.Relaunch(newApk, newStarter), decision)
        assertEquals(
            listOf("/system/bin/setsid", newStarter.value, "--apk=${newApk.value}"),
            upgradeCommand(decision as UpgradeDecision.Relaunch, ServerPower.ROOT),
        )
        assertEquals(
            listOf("/system/bin/setsid", newStarter.value, "--apk=${newApk.value}", "--drop"),
            upgradeCommand(decision, ServerPower.ROOT_DROPPED),
        )
    }

    @Test
    fun `missing starter does not relaunch`() {
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = oldApk,
                    installedApk = newApk,
                    starter = newStarter,
                    starterExecutable = false,
                    isGenuine = true,
                    attempts = 0,
                )
            )
        assertEquals(UpgradeDecision.MissingStarter, decision)
    }

    @Test
    fun `attempt budget stops relaunch loops`() {
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = oldApk,
                    installedApk = newApk,
                    starter = newStarter,
                    starterExecutable = true,
                    isGenuine = true,
                    attempts = MAX_UPGRADE_ATTEMPTS,
                )
            )
        assertEquals(UpgradeDecision.BudgetExhausted, decision)
    }

    @Test
    fun `nothing is run of a manager whose signer could not be read`() {
        for (attempts in 0..MAX_UPGRADE_ATTEMPTS) {
            for (starterExecutable in listOf(true, false)) {
                val check = UpgradeCheck(oldApk, newApk, newStarter, starterExecutable, isGenuine = false, attempts)
                assertEquals(UpgradeDecision.Unverified, decideServerUpgrade(check))
            }
        }
    }

    @Test
    fun `a manager is asked about again while an update settles, and then left alone`() {
        fun find(installed: List<ApkPath?>, genuine: List<Boolean>): Pair<ApkPath?, List<Long>> {
            val apks = installed.iterator()
            val answers = genuine.iterator()
            val pauses = mutableListOf<Long>()
            return genuineApk(apks::next, answers::next, { pauses += it }) to pauses
        }
        assertEquals(newApk to emptyList<Long>(), find(listOf(newApk), listOf(true)))
        assertEquals(newApk to listOf(50L, 150L), find(listOf(null, oldApk, newApk), listOf(false, true)))
        assertEquals(null to listOf(50L, 150L, 400L, 1000L), find(List(5) { newApk }, List(5) { false }))
    }

    @Test
    fun `upgrade settle backoff is short and bounded`() {
        assertEquals(50L, nextUpgradeSettleDelayMs(0))
        assertEquals(150L, nextUpgradeSettleDelayMs(1))
        assertEquals(400L, nextUpgradeSettleDelayMs(2))
        assertEquals(1000L, nextUpgradeSettleDelayMs(3))
        assertEquals(null, nextUpgradeSettleDelayMs(4))
    }

    @Test
    fun `fallback keeps running only when server hash matches`() {
        val hashA = ServerHash("a".repeat(64))
        val hashB = ServerHash("b".repeat(64))
        assertEquals(FallbackAction.KEEP_RUNNING, decideUpgradeFallback(hashA, hashA))
        assertEquals(FallbackAction.EXIT_OUTDATED, decideUpgradeFallback(hashA, hashB))
        assertEquals(FallbackAction.EXIT_OUTDATED, decideUpgradeFallback(hashA, null))
        assertEquals(FallbackAction.EXIT_OUTDATED, decideUpgradeFallback(ServerHash(""), ServerHash("")))
    }
}
