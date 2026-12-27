package rikka.shizuku.server.util

import android.content.pm.IPackageManager
import android.content.pm.PackageInfo
import android.os.Build
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kirizuku.log.Log
import kirizuku.log.ServerEvent

object InstalledPackagesCompat {

    private const val PARCELED_LIST_SLICE = "android.content.pm.ParceledListSlice"

    fun getInstalledPackagesNoThrow(flags: Long, userId: Int): List<PackageInfo> =
        try {
            getInstalledPackages(flags, userId)
        } catch (
            // Any failure to list reads as an empty list, which callers take as unreadable, with a record.
            @Suppress("TooGenericExceptionCaught") e: Throwable) {
            Log.event(ServerEvent.PackagesUnlistable(userId, e))
            emptyList()
        }

    private fun getInstalledPackages(flags: Long, userId: Int): List<PackageInfo> {
        // A process with an Application has a context and so a package manager of its own, and that is the cheap way
        // to the answer. A process without one - this server, a bare app_process - has to build a system context
        // first, which means ActivityThread.systemMain(): a Resources and an overlay configuration, over a second of a
        // loaded phone's time at start-up measured in the server's log (service_manager_slow, idmap2, OverlayConfig) -
        // for a list that the package manager service hands out directly. So there the service is asked first, and
        // the system context is the way out only if it will not answer. The caller is the same uid either way, and the
        // list is the same.
        val applicationPackageManager = applicationPackageManagerOrNull()
        if (applicationPackageManager != null) {
            return runCatchingException { viaPackageManagerObject(applicationPackageManager, flags, userId) }
                ?: viaHiddenService(flags, userId)
        }
        return runCatchingException { viaHiddenService(flags, userId) }
            ?: viaPackageManagerObject(systemContextPackageManager(), flags, userId)
    }

    /** [block]'s answer, or null when it threw an Exception: then the other way is tried. */
    private inline fun <T : Any> runCatchingException(block: () -> T): T? =
        try {
            block()
        } catch (
            // No such method on this package manager, or it failed: the other way is tried instead.
            @Suppress("TooGenericExceptionCaught") ignored: Exception) {
            null
        }

    private fun viaPackageManagerObject(packageManager: Any, flags: Long, userId: Int): List<PackageInfo> {
        val method =
            packageManager.javaClass.getMethod(
                "getInstalledPackagesAsUser",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        return packageInfos(invoke(method, packageManager, flags.toInt(), userId))
    }

    private fun viaHiddenService(flags: Long, userId: Int): List<PackageInfo> =
        listThrough(hiddenPackageManager(), flags, userId)

    /** The list as [packageManager], an `IPackageManager`, answers it; from any process that may ask it. */
    fun listThrough(packageManager: Any, flags: Long, userId: Int): List<PackageInfo> {
        val owner = packageManagerInterface(packageManager)
        val result =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val method =
                    owner.getMethod("getInstalledPackages", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                invoke(method, packageManager, flags, userId)
            } else {
                val method =
                    owner.getMethod("getInstalledPackages", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                invoke(method, packageManager, flags.toInt(), userId)
            }
        result ?: return emptyList()

        val resultClassName = result.javaClass.name
        check(resultClassName.startsWith(PARCELED_LIST_SLICE) || resultClassName.contains("PackageInfoList")) {
            "Unsupported getInstalledPackages return type: $resultClassName"
        }
        return packageInfos(result.javaClass.getMethod("getList").invoke(result))
    }

    /** The platform's own list, which holds package infos; anything else in it is not one. */
    private fun packageInfos(list: Any?): List<PackageInfo> =
        (list as? List<*>).orEmpty().filterIsInstance<PackageInfo>()

    /**
     * The class to look the method up on: the interface when the object implements it, otherwise the object's own
     * class. A binder proxy is a private nested class, and a method found on it cannot be invoked from here, where the
     * interface's is a public one the proxy answers to.
     */
    private fun packageManagerInterface(packageManager: Any): Class<*> =
        if (packageManager is IPackageManager) IPackageManager::class.java else packageManager.javaClass

    private fun hiddenPackageManager(): Any {
        val field = Class.forName("rikka.hidden.compat.Services").getDeclaredField("packageManager")
        field.isAccessible = true
        val service = checkNotNull(field.get(null)) { "rikka.hidden.compat.Services has no package manager" }
        return checkNotNull(service.javaClass.getMethod("get").invoke(service)) { "no package manager service" }
    }

    /** The package manager of the Application this process has, or null when it has none. */
    private fun applicationPackageManagerOrNull(): Any? {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val activityThread = activityThreadClass.getMethod("currentActivityThread").invoke(null)
        val application = activityThread?.let { activityThreadClass.getMethod("getApplication").invoke(it) }
        return application?.let { it.javaClass.getMethod("getPackageManager").invoke(it) }
    }

    /** The package manager of a system context, which has to be built: the expensive way. */
    private fun systemContextPackageManager(): Any {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val activityThread = activityThreadClass.getMethod("systemMain").invoke(null)
        val systemContext = checkNotNull(activityThreadClass.getMethod("getSystemContext").invoke(activityThread))
        return checkNotNull(systemContext.javaClass.getMethod("getPackageManager").invoke(systemContext))
    }

    /** [method]'s answer, with the platform's own exception rethrown rather than its reflective wrapper. */
    private fun invoke(method: Method, receiver: Any, vararg args: Any): Any? =
        try {
            method.invoke(receiver, *args)
        } catch (e: InvocationTargetException) {
            throw when (val cause = e.cause) {
                is ReflectiveOperationException,
                is RuntimeException,
                is Error -> cause
                else -> e
            }
        }
}
