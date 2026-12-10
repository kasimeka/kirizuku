// app_process runs this class by name (proguard-rules.pro keeps it), so the class is `kish`.
@file:JvmName("kish")

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.system.Os
import dalvik.system.PathClassLoader
import kotlin.system.exitProcess
import moe.shizuku.kish.loader.BuildConfig

/*
 * kish.dex: run by app_process as a terminal app (CLASSPATH=kish.dex app_process / kish ...). It asks the package
 * manager where the manager is installed, and runs the kish class out of that APK, so this small file stays good across
 * the manager's updates. A terminal app can find the APK no other way: it may not run pm, nor read what the shell user
 * leaves for it.
 */

private const val PER_USER_RANGE = 100_000

// A command-line tool: its stderr is what the person at the terminal reads, not a log.
fun main(args: Array<String>) {
    val manager = System.getenv("KISH_MANAGER_ID")?.takeIf { it.isNotEmpty() } ?: BuildConfig.MANAGER_APPLICATION_ID
    val info = applicationInfo(manager, Os.getuid() / PER_USER_RANGE)
    if (info == null) {
        System.err.println("kish: $manager is not installed (set KISH_MANAGER_ID for a hidden copy)")
        exitProcess(1)
    }

    System.setProperty("kish.apk", info.sourceDir)
    System.setProperty("kish.libs", info.nativeLibraryDir)
    // The boot class loader as parent, so that the manager's own kish class is found, not this one.
    val installed = PathClassLoader(info.sourceDir, info.nativeLibraryDir, ClassLoader.getSystemClassLoader().parent)
    Thread.currentThread().contextClassLoader = installed
    val _ = installed.loadClass("kish").getMethod("main", Array<String>::class.java).invoke(null, args)
}

/** IPackageManager.getApplicationInfo, whose flags are an int before Android 13 and a long since. */
@SuppressLint("PrivateApi") // app_process runs outside an app's hidden API policy; the dex has no stubs to link.
private fun applicationInfo(packageName: String, userId: Int): ApplicationInfo? {
    val binder =
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "package")
            as IBinder?
    val stub = Class.forName("android.content.pm.IPackageManager\$Stub")
    val packages = checkNotNull(stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder))
    val method =
        packages.javaClass.methods.firstOrNull {
            val types = it.parameterTypes
            it.name == "getApplicationInfo" && types.size == 3 && types[0] == String::class.java
        } ?: throw NoSuchMethodException("IPackageManager.getApplicationInfo")
    val flags: Any = if (method.parameterTypes[1] == Long::class.javaPrimitiveType) 0L else 0
    return method.invoke(packages, packageName, flags, userId) as ApplicationInfo?
}
