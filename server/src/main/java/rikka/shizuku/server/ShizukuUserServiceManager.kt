package rikka.shizuku.server

import android.content.pm.PackageInfo
import java.io.File
import moe.shizuku.starter.ServiceStarter
import rikka.shizuku.server.ktx.workerHandler
import rikka.shizuku.server.util.Android17Compat
import rikka.shizuku.server.util.UsersCompat

/** How kirizuku starts user services, and how it notices that the app behind one went away or was updated. */
class ShizukuUserServiceManager(private val manager: String, private val isManagerGenuine: () -> Boolean) :
    UserServiceHost {

    private val apkChangedListeners = HashMap<UserServiceRecord, ApkChangedListener>()

    override fun startCommand(launch: UserServiceLaunch, appProcess: AppProcess): String {
        val binary =
            if (appProcess == AppProcess.ThirtyTwoBit && File(APP_PROCESS_32).exists()) APP_PROCESS_32 else APP_PROCESS
        val managerApk =
            genuineApk(
                installed = { ManagerApp.applicationInfo(manager)?.let { ApkPath(it.sourceDir) } },
                isManagerGenuine,
                pause = Thread::sleep,
            )
        checkNotNull(managerApk) { "kirizuku is not installed, or it cannot be told whether it is genuine" }
        return ServiceStarter.commandForUserService(binary, managerApk.value, manager, launch)
    }

    override fun onRecordCreated(record: UserServiceRecord, packageInfo: PackageInfo) {
        val listener =
            object : ApkChangedListener {
                override fun onApkChanged() {
                    val newSourceDir = sourceDirOf(record.key.packageName)
                    if (newSourceDir == null) {
                        record.remove()
                    } else {
                        ApkChangedObservers.stop(this)
                        follow(record, newSourceDir, this, attempt = 0)
                    }
                }
            }

        synchronized(apkChangedListeners) { apkChangedListeners[record] = listener }
        follow(record, checkNotNull(packageInfo.applicationInfo).sourceDir, listener, attempt = 0)
    }

    /**
     * An update may still name the folder it is about to take away; it is asked for again until the new one is there.
     */
    internal fun follow(record: UserServiceRecord, sourceDir: String, listener: ApkChangedListener, attempt: Int) {
        synchronized(apkChangedListeners) {
            if (apkChangedListeners[record] !== listener || ApkChangedObservers.start(sourceDir, listener)) return
        }
        val delayMs = nextUpgradeSettleDelayMs(attempt)
        if (delayMs == null) {
            record.remove()
            return
        }
        val _ = workerHandler.postDelayed({ lookAgain(record, listener, attempt + 1) }, delayMs)
    }

    private fun lookAgain(record: UserServiceRecord, listener: ApkChangedListener, attempt: Int) {
        val sourceDir = sourceDirOf(record.key.packageName)
        if (sourceDir == null) record.remove() else follow(record, sourceDir, listener, attempt)
    }

    internal fun sourceDirOf(packageName: String): String? =
        UsersCompat.getUserIdsNoThrow().firstNotNullOfOrNull {
            Android17Compat.getPackageInfo(packageName, 0, it)?.applicationInfo?.sourceDir
        }

    override fun onRecordRemoved(record: UserServiceRecord) {
        val listener = synchronized(apkChangedListeners) { apkChangedListeners.remove(record) }
        listener?.let(ApkChangedObservers::stop)
    }

    private companion object {
        const val APP_PROCESS = "/system/bin/app_process"
        const val APP_PROCESS_32 = "/system/bin/app_process32"
    }
}
