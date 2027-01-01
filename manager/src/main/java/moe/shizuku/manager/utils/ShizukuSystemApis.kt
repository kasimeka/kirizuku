package moe.shizuku.manager.utils

import android.content.pm.IPackageManager
import android.content.pm.PackageInfo
import android.content.pm.UserInfo
import android.os.IUserManager
import android.os.ServiceManager
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import rikka.hidden.compat.PackageManagerApis
import rikka.hidden.compat.PermissionManagerApis
import rikka.hidden.compat.UserManagerApis
import rikka.hidden.compat.util.SystemServiceBinder
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.server.util.InstalledPackagesCompat
import rikka.shizuku.server.util.UsersCompat

object ShizukuSystemApis {

    init {
        SystemServiceBinder.setOnGetBinderListener {
            return@setOnGetBinderListener ShizukuBinderWrapper(it)
        }
    }

    /** Not through `UserManagerApis`, which does not know the call's shape on Android 17. */
    fun getUsersAsShell(): List<UserInfo> {
        val binder = ShizukuBinderWrapper(ServiceManager.getService("user"))
        return checkNotNull(UsersCompat.readUsers(IUserManager.Stub.asInterface(binder))) { "no users could be read" }
    }

    /** Null for a user that does not exist: the compat library says @NonNull, but IUserManager returns null. */
    fun getUserInfoAsShell(userId: Int): UserInfo? = UserManagerApis.getUserInfo(userId)

    /**
     * Every installed package, as the shell sees it.
     *
     * Not through `getInstalledPackagesNoThrow`, whose first act is to try the *caller's* package manager: inside the
     * server that is the system's, and privileged; inside this app it is the app's own, and filtered, so the list would
     * come back missing user apps. And not through `PackageManagerApis`, which does not know the type Android 17
     * answers with.
     */
    fun getInstalledPackagesAsShell(flags: Long, userId: Int): List<PackageInfo> =
        getInstalledPackagesAsShellOrNull(flags, userId).orEmpty()

    fun getInstalledPackagesAsShellOrNull(flags: Long, userId: Int): List<PackageInfo>? {
        if (!ShizukuStateMachine.isRunning()) return null
        return runCatching {
                val binder = ShizukuBinderWrapper(ServiceManager.getService("package"))
                InstalledPackagesCompat.listThrough(IPackageManager.Stub.asInterface(binder), flags, userId)
            }
            .onFailure { Log.event(ShellEvent(PACKAGES_FAILED, error = ErrorClass.of(it), user = userId)) }
            .getOrNull()
    }

    /**
     * One package's record, read as the shell.
     *
     * The companion to the list above, and needed for the same reason: a list the shell handed over can name a package
     * this app's own package manager cannot look up, so the detail behind a row has to be read the way the row was.
     */
    fun getPackageInfoAsShell(packageName: String, flags: Long, userId: Int): PackageInfo? {
        if (!ShizukuStateMachine.isRunning()) return null
        return runCatching {
                PackageManagerApis.getPackageInfoNoThrow(packageName, flags, userId)
            }
            .getOrNull()
    }

    fun queryPackageInfoAsShell(
        packageName: String,
        flags: Long,
        userId: Int,
    ): Result<PackageInfo?> {
        if (!ShizukuStateMachine.isRunning()) {
            return Result.failure(IllegalStateException("Shizuku is not running"))
        }
        return runCatching {
            PackageManagerApis.getPackageInfo(packageName, flags, userId)
        }
    }

    fun grantRuntimePermission(packageName: String, permissionName: String, userId: Int) {
        if (!ShizukuStateMachine.isRunning()) return
        PermissionManagerApis.grantRuntimePermission(packageName, permissionName, userId)
    }

    fun revokeRuntimePermission(packageName: String, permissionName: String, userId: Int) {
        if (!ShizukuStateMachine.isRunning()) return
        PermissionManagerApis.revokeRuntimePermission(packageName, permissionName, userId)
    }
}
