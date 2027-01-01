package rikka.shizuku.server

import android.content.pm.ApplicationInfo
import android.os.Handler
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kirizuku.log.ServerExit
import kotlin.system.exitProcess
import moe.shizuku.server.BuildConfig

private const val MANAGER_APK_SETTLE_MS = 1500L

/** The shell of [decideServerUpgrade]: follows the manager's APK and relaunches the server from an updated one. */
internal class ManagerApkWatch(
    private val manager: String,
    runningApk: String,
    private val mainHandler: Handler,
    private val power: ServerPower,
    private val host: Host,
) : ApkChangedListener {

    /** The server that the watch belongs to. */
    interface Host {
        /** Before this process ends. */
        fun savePermissions()

        /** Each time the installed manager is read; whether it was shown to be genuine. */
        fun onInstalled(manager: ApplicationInfo): Boolean

        /** The server keeps running on an update it could not relaunch from. */
        fun onKept()
    }

    private val runningSourceDir = ApkPath(runningApk)
    private var upgradeAttempts = 0
    private val retryPending = AtomicBoolean()

    override fun onApkChanged() {
        val _ = mainHandler.post { onManagerApkChanged(settleRetry = 0) }
    }

    /**
     * The observer is one-shot and an update moves the APK, so it is re-armed on the current path. Delayed: the old APK
     * goes before the package manager has recorded the new one.
     */
    fun watch(sourceDir: String) {
        ManagerApp.linkStarter(manager)
        if (!start(sourceDir)) {
            retry()
            return
        }
        val _ =
            mainHandler.postDelayed(
                {
                    val installed = ManagerApp.applicationInfo(manager) ?: return@postDelayed exitMissing()
                    val _ = host.onInstalled(installed)
                    if (sourceDir != installed.sourceDir || !File(sourceDir).exists()) {
                        onManagerApkChanged()
                    }
                },
                MANAGER_APK_SETTLE_MS,
            )
    }

    private fun start(sourceDir: String): Boolean {
        ApkChangedObservers.stop(this)
        return ApkChangedObservers.start(sourceDir, this)
    }

    private fun retry() {
        if (!retryPending.compareAndSet(false, true)) return
        Log.event(ServerEvent.ManagerApkWatchRetry)
        val _ =
            mainHandler.postDelayed(
                {
                    retryPending.set(false)
                    onManagerApkChanged()
                },
                MANAGER_APK_SETTLE_MS,
            )
    }

    private fun onManagerApkChanged(settleRetry: Int = 0) {
        val installed = ManagerApp.applicationInfo(manager)
        if (installed == null) {
            val delay = nextUpgradeSettleDelayMs(settleRetry)
            if (delay != null) {
                val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                return
            }
            exitMissing()
        }
        val isGenuine = host.onInstalled(installed)
        val starterFile = File(installed.nativeLibraryDir, "libshizuku.so")
        val decision =
            decideServerUpgrade(
                UpgradeCheck(
                    runningApk = runningSourceDir,
                    installedApk = ApkPath(installed.sourceDir),
                    starter = StarterPath(starterFile.path),
                    starterExecutable = starterFile.isFile && starterFile.canExecute(),
                    isGenuine = isGenuine,
                    attempts = upgradeAttempts,
                )
            )
        if (decision != UpgradeDecision.Unverified) ManagerApp.linkStarter(manager)
        when (decision) {
            UpgradeDecision.Unverified -> {
                val delay = nextUpgradeSettleDelayMs(settleRetry) ?: exitMissing()
                val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
            }
            UpgradeDecision.AlreadyCurrent -> {
                val delay = nextUpgradeSettleDelayMs(settleRetry)
                if (delay != null && !File(runningSourceDir.value).exists()) {
                    val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                } else {
                    watch(installed.sourceDir)
                }
            }
            UpgradeDecision.MissingStarter -> {
                val delay = nextUpgradeSettleDelayMs(settleRetry)
                if (delay != null) {
                    val _ = mainHandler.postDelayed({ onManagerApkChanged(settleRetry + 1) }, delay)
                } else {
                    handleUpgradeFallback(ApkPath(installed.sourceDir))
                }
            }
            UpgradeDecision.BudgetExhausted -> handleUpgradeFallback(ApkPath(installed.sourceDir))
            is UpgradeDecision.Relaunch -> relaunchForUpgrade(decision)
        }
    }

    private fun relaunchForUpgrade(plan: UpgradeDecision.Relaunch) {
        upgradeAttempts++
        host.savePermissions()
        ApkChangedObservers.stop(this)
        val launched =
            try {
                val devNull = File("/dev/null")
                val _ =
                    ProcessBuilder(upgradeCommand(plan, power))
                        .redirectInput(devNull)
                        .redirectOutput(devNull)
                        .redirectError(devNull)
                        .start()
                true
            } catch (
                // Fall back to hash-gated exit/keep decision if spawning the replacement starter fails.
                @Suppress("TooGenericExceptionCaught") _: Throwable) {
                false
            }
        if (!launched) {
            handleUpgradeFallback(plan.apk)
            return
        }
        // Fail closed if the replacement starter crashes before killing this process.
        val _ = mainHandler.postDelayed({ handleUpgradeFallback(plan.apk) }, UPGRADE_SELF_EXIT_MS)
    }

    private fun handleUpgradeFallback(installedApk: ApkPath) {
        val action = decideUpgradeFallback(ServerHash(BuildConfig.SERVER_HASH), readServerHashFromApk(installedApk))
        when (action) {
            FallbackAction.EXIT_OUTDATED -> exitOutdatedServer()
            FallbackAction.KEEP_RUNNING -> {
                watch(installedApk.value)
                host.onKept()
            }
        }
    }

    private fun exitMissing(): Nothing {
        host.savePermissions()
        ManagerApp.exitMissing()
    }

    private fun exitOutdatedServer(): Nothing {
        host.savePermissions()
        Log.ended(ServerExit.managerAsked())
        ServerWatchdog.stop()
        exitProcess(0)
    }
}
