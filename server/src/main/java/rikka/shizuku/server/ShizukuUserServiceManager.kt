package rikka.shizuku.server

import android.content.pm.PackageInfo
import java.io.File
import moe.shizuku.starter.ServiceStarter
import rikka.shizuku.server.util.Android17Compat
import rikka.shizuku.server.util.UsersCompat

/** How kirizuku starts user services, and how it notices that the app behind one went away or was updated. */
class ShizukuUserServiceManager(private val manager: String) : UserServiceHost {

    private val apkChangedListeners = HashMap<UserServiceRecord, ApkChangedListener>()

    override fun startCommand(launch: UserServiceLaunch, appProcess: AppProcess): String {
        val binary =
            if (appProcess == AppProcess.ThirtyTwoBit && File(APP_PROCESS_32).exists()) APP_PROCESS_32 else APP_PROCESS
        val managerApk =
            checkNotNull(Android17Compat.getApplicationInfo(manager, 0, 0)) { "kirizuku is not installed" }.sourceDir
        return ServiceStarter.commandForUserService(binary, managerApk, manager, launch)
    }

    override fun onRecordCreated(record: UserServiceRecord, packageInfo: PackageInfo) {
        val packageName = packageInfo.packageName
        val listener =
            object : ApkChangedListener {
                override fun onApkChanged() {
                    val newSourceDir =
                        UsersCompat.getUserIdsNoThrow().firstNotNullOfOrNull {
                            Android17Compat.getPackageInfo(packageName, 0, it)?.applicationInfo?.sourceDir
                        }
                    if (newSourceDir == null) {
                        record.remove()
                    } else {
                        ApkChangedObservers.stop(this)
                        val _ = ApkChangedObservers.start(newSourceDir, this)
                    }
                }
            }

        val _ = ApkChangedObservers.start(checkNotNull(packageInfo.applicationInfo).sourceDir, listener)
        synchronized(apkChangedListeners) { apkChangedListeners[record] = listener }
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
