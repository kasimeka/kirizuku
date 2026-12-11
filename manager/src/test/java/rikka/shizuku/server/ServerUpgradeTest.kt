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
                    attempts = 0,
                )
            )
        assertEquals(UpgradeDecision.Relaunch(newApk, newStarter), decision)
        assertEquals(
            listOf("/system/bin/setsid", newStarter.value, "--apk=${newApk.value}"),
            upgradeCommand(decision as UpgradeDecision.Relaunch),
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
                    attempts = MAX_UPGRADE_ATTEMPTS,
                )
            )
        assertEquals(UpgradeDecision.BudgetExhausted, decision)
    }

    @Test
    fun `upgrade settle backoff is short and bounded`() {
        assertEquals(50L, nextUpgradeSettleDelayMs(0))
        assertEquals(150L, nextUpgradeSettleDelayMs(1))
        assertEquals(400L, nextUpgradeSettleDelayMs(2))
        assertEquals(1000L, nextUpgradeSettleDelayMs(3))
        assertEquals(null, nextUpgradeSettleDelayMs(4))
    }
}
