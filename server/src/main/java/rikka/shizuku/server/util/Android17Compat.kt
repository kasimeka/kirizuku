package rikka.shizuku.server.util

import android.content.pm.ApplicationInfo
import android.content.pm.IPackageManager
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.ServiceManager
import android.permission.IPermissionManager
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import rikka.hidden.compat.PackageManagerApis
import rikka.hidden.compat.PermissionManagerApis
import rikka.shizuku.server.util.ShapedCalls.Invocation

/**
 * What the platform answers to the [library]'s call, or to the [shaped] one when this Android lacks the method that the
 * library calls. Null for any other failure, as for what is not installed.
 */
fun <T : Any> platformAnswer(library: () -> T?, shaped: () -> T?): T? =
    runCatching(library).getOrElse { if (it is NoSuchMethodError) shaped() else null }

/**
 * Android 17 put a device id into the permission manager's methods, as an int on some builds and a string on others, so
 * every known shape is tried; when none fits, the server's log says so instead of a grant going missing silently.
 */
object Android17Compat {

    private const val DEVICE_ID_DEFAULT = 0

    /** The device id the platform understands as "this device", as a string, and as a name. */
    private const val DEVICE_ID_DEFAULT_STRING = "default"

    /** What the platform records as the caller of a permission change made from here. */
    private const val CALLER = "shizuku"

    private val packageManager =
        CachedService(
            { IPackageManager.Stub.asInterface(ServiceManager.getService("package")) },
            ServerEvent::PackageManagerMissing,
        )

    private val permissionManager =
        CachedService(
            { IPermissionManager.Stub.asInterface(ServiceManager.getService("permissionmgr")) },
            ServerEvent::PermissionManagerMissing,
        )

    /** The first overload of [name] on [owner] that runs with one of [candidates], or null when none does. */
    private fun firstThatRuns(
        owner: Class<*>,
        service: Any,
        name: String,
        vararg candidates: Array<out Any>,
    ): Invocation.Ran? =
        ShapedCalls.overloads(owner, name).firstNotNullOfOrNull {
            ShapedCalls.invokeFirst(it, service, *candidates) as? Invocation.Ran
        }

    fun getPackageInfo(packageName: String, flags: Long, userId: Int): PackageInfo? =
        platformAnswer(
            library = { PackageManagerApis.getPackageInfo(packageName, flags, userId) },
            shaped = {
                packageManager.get()?.let { pm ->
                    val ran =
                        firstThatRuns(
                            IPackageManager::class.java,
                            pm,
                            "getPackageInfo",
                            arrayOf<Any>(packageName, flags, userId),
                            arrayOf<Any>(packageName, flags, DEVICE_ID_DEFAULT, userId),
                        )
                    if (ran == null) Log.event(ServerEvent.PackageInfoUnsupported(packageName, userId))
                    ran?.result as? PackageInfo
                }
            },
        )

    fun getApplicationInfo(packageName: String, flags: Long, userId: Int): ApplicationInfo? =
        platformAnswer(
            library = { PackageManagerApis.getApplicationInfo(packageName, flags, userId) },
            shaped = {
                packageManager.get()?.let { pm ->
                    val ran =
                        firstThatRuns(
                            IPackageManager::class.java,
                            pm,
                            "getApplicationInfo",
                            arrayOf<Any>(packageName, flags, userId),
                            arrayOf<Any>(packageName, flags, DEVICE_ID_DEFAULT, userId),
                        )
                    if (ran == null) Log.event(ServerEvent.ApplicationInfoUnsupported(packageName, userId))
                    ran?.result as? ApplicationInfo
                }
            },
        )

    fun getPermissionInfo(permissionName: String): PermissionInfo? =
        permissionInfoFromPermissionManager(permissionName) ?: permissionInfoFromPackageManager(permissionName)

    private fun permissionInfoFromPermissionManager(permissionName: String): PermissionInfo? =
        permissionManager.get()?.let { pm ->
            firstThatRuns(
                    IPermissionManager::class.java,
                    pm,
                    "getPermissionInfo",
                    arrayOf<Any>(permissionName, CALLER, 0),
                )
                ?.result as? PermissionInfo
        }

    private fun permissionInfoFromPackageManager(permissionName: String): PermissionInfo? =
        packageManager.get()?.let { pm ->
            firstThatRuns(
                    IPackageManager::class.java,
                    pm,
                    "getPermissionInfo",
                    arrayOf<Any>(permissionName, CALLER, 0),
                    arrayOf<Any>(permissionName, 0),
                )
                ?.result as? PermissionInfo
        }

    /** Whether the process with [uid] holds [permissionName]; no answer reads as not granted. */
    fun checkPermission(permissionName: String, uid: Int): Int =
        answeredPermission(permissionName, uid) ?: PackageManager.PERMISSION_DENIED

    /** As [checkPermission], but null, with a record, when the platform gives no answer. */
    fun answeredPermission(permissionName: String, uid: Int): Int? =
        try {
            PermissionManagerApis.checkPermission(permissionName, uid)
        } catch (_: NoSuchMethodError) {
            checkPermissionShaped(permissionName, uid)
        } catch (
            // Any failure of the platform call: there is no answer.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.PermissionCheckFailed(uid, tr))
            null
        }

    private fun checkPermissionShaped(permissionName: String, uid: Int): Int? {
        val pm = permissionManager.get() ?: return null
        val viaPermissions =
            ShapedCalls.overloads(IPermissionManager::class.java, "checkPermission").firstNotNullOfOrNull {
                answer(
                    ShapedCalls.invokeFirst(
                        it,
                        pm,
                        arrayOf<Any>(permissionName, DEVICE_ID_DEFAULT, uid),
                        arrayOf<Any>(permissionName, uid),
                    )
                )
            }
        return viaPermissions
            ?: packageManager.get()?.let { npm ->
                ShapedCalls.overloads(IPackageManager::class.java, "checkUidPermission").firstNotNullOfOrNull {
                    answer(
                        ShapedCalls.invokeFirst(
                            it,
                            npm,
                            arrayOf<Any>(uid, permissionName),
                            arrayOf<Any>(permissionName, uid),
                        )
                    )
                }
            }
    }

    private fun answer(invocation: Invocation): Int? = (invocation as? Invocation.Ran)?.result as? Int

    /** Grants a runtime permission, and says whether the platform was reached; a failure is logged here. */
    fun grantRuntimePermission(packageName: String, permissionName: String, userId: Int): Boolean =
        try {
            PermissionManagerApis.grantRuntimePermission(packageName, permissionName, userId)
            true
        } catch (_: NoSuchMethodError) {
            val ran =
                permissionManager.get()?.let { pm ->
                    firstThatRuns(
                        IPermissionManager::class.java,
                        pm,
                        "grantRuntimePermission",
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT, userId),
                        arrayOf<Any>(packageName, permissionName, userId),
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT, userId, CALLER),
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT_STRING, userId, CALLER),
                    )
                }
            if (ran == null) Log.event(ServerEvent.GrantUnsupported(packageName, userId))
            ran != null
        } catch (
            // Any failure of the platform call: the grant did not happen, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.GrantFailed(packageName, userId, tr))
            false
        }

    /** Revokes a runtime permission, and says whether the platform was reached; a failure is logged here. */
    fun revokeRuntimePermission(packageName: String, permissionName: String, userId: Int): Boolean =
        try {
            PermissionManagerApis.revokeRuntimePermission(packageName, permissionName, userId)
            true
        } catch (_: NoSuchMethodError) {
            val ran =
                permissionManager.get()?.let { pm ->
                    firstThatRuns(
                        IPermissionManager::class.java,
                        pm,
                        "revokeRuntimePermission",
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT, userId, CALLER),
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT_STRING, userId, CALLER),
                        arrayOf<Any>(packageName, permissionName, DEVICE_ID_DEFAULT, userId),
                        arrayOf<Any>(packageName, permissionName, userId),
                    )
                }
            if (ran == null) Log.event(ServerEvent.RevokeUnsupported(packageName, userId))
            ran != null
        } catch (
            // Any failure of the platform call: the revoke did not happen, with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.RevokeFailed(packageName, userId, tr))
            false
        }
}
