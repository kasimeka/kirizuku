package rikka.shizuku.server

import android.content.pm.ApplicationInfo
import android.system.ErrnoException
import android.system.Os
import java.io.File
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kirizuku.log.ServerExit
import kirizuku.log.ShellUser
import kotlin.system.exitProcess
import rikka.shizuku.server.util.Android17Compat

/** The manager that the server started for, whose [signer] any later one must have too. */
internal data class StartedManager(val packageName: String, val info: ApplicationInfo, val signer: SignerSha256)

/** The manager app as the server finds it on disk: what both [ShizukuService] and [ManagerApkWatch] read of it. */
internal object ManagerApp {

    fun applicationInfo(manager: String): ApplicationInfo? = Android17Compat.getApplicationInfo(manager, 0, 0)

    fun exitMissing(): Nothing {
        Log.ended(ServerExit.managerUninstalled())
        exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
    }

    fun starter(info: ApplicationInfo): File = File(info.nativeLibraryDir, "libshizuku.so")

    /** A short path for the USB start command instead of the APK's randomised folder; one rename, never missing. */
    @Synchronized
    fun linkStarter(manager: String) {
        val ai = applicationInfo(manager) ?: return
        val starter = starter(ai)
        val link = File(ServerConstants.STARTER_LINK)
        val staged = File(link.path + ".new")
        try {
            ShellUser.act {
                val _ = staged.delete()
                Os.symlink(starter.path, staged.path)
                Os.rename(staged.path, link.path)
            }
        } catch (e: ErrnoException) {
            Log.event(ServerEvent.StarterLinkFailed(e))
        }
    }
}
