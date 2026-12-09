package moe.shizuku.manager.manage

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.log.ShellWhat
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.runShellCommand

/** From the shell first: since Android 11 package visibility silently drops apps from the local list. */
object InstalledPackages {

    /** An empty shell answer is a failed one. */
    // The local list is the fallback, and its blind spots are the reason the shell is asked first.
    @SuppressLint("QueryPermissionsNeeded")
    fun all(context: Context, flags: Int): List<PackageInfo> {
        val fromShell =
            ShizukuSystemApis.getInstalledPackagesAsShell(
                flags.toLong(),
                UserHandleCompat.myUserId(),
            )
        if (fromShell.isNotEmpty()) return fromShell

        Log.event(ShellEvent(ShellWhat.PACKAGES_FROM_APP))

        return runCatching { context.packageManager.getInstalledPackages(flags) }
            .onFailure { Log.event(ShellEvent(ShellWhat.PACKAGES_FAILED, error = ErrorClass.of(it))) }
            .getOrDefault(emptyList())
    }

    /** Keyed by uid too: a work profile can hold the same package name. */
    fun allUsers(context: Context, flags: Int): List<PackageInfo> {
        if (!ShizukuStateMachine.isRunning()) return all(context, flags)

        val seen = mutableSetOf<String>()
        val packages = mutableListOf<PackageInfo>()
        ShizukuSystemApis.getUsers().forEach { user ->
            ShizukuSystemApis.getInstalledPackagesAsShell(flags.toLong(), user.id).forEach { pi ->
                val uid = pi.applicationInfo?.uid ?: return@forEach
                if (seen.add("${pi.packageName}#$uid")) packages += pi
            }
        }
        return packages.ifEmpty { all(context, flags) }
    }

    fun one(context: Context, packageName: String, flags: Int): PackageInfo? {
        val fromShell =
            ShizukuSystemApis.getPackageInfoAsShell(
                packageName,
                flags.toLong(),
                UserHandleCompat.myUserId(),
            )
        if (fromShell != null) return fromShell

        return runCatching { context.packageManager.getPackageInfo(packageName, flags) }.getOrNull()
    }

    private val LauncherCategories =
        listOf(
            "android.intent.category.LAUNCHER",
            "android.intent.category.LEANBACK_LAUNCHER",
        )

    /** Null without a shell. `getLaunchIntentForPackage` is blind to invisible packages, which would read as hidden. */
    fun launchable(): Set<String>? {
        if (!ShizukuStateMachine.isRunning()) return null

        val found = mutableSetOf<String>()
        LauncherCategories.forEach { category ->
            val command = "cmd package query-activities --brief" + " -a android.intent.action.MAIN -c $category"
            val output = runShellCommand(command) ?: return null

            output
                .lineSequence()
                .map { it.trim() }
                .filter { it.contains('/') }
                .map { it.substringBefore('/') }
                .filter { it.isNotEmpty() }
                .forEach { found += it }
        }

        return found
    }

    fun launcherless(context: Context, apps: List<PackageInfo>): Set<String> {
        val launchable = launchable()
        if (launchable != null) {
            return apps.filterNot { it.packageName in launchable }.map { it.packageName }.toSet()
        }

        val pm = context.packageManager
        return apps
            .filterNot { pi ->
                runCatching {
                        pm.getLaunchIntentForPackage(pi.packageName) != null ||
                            pm.queryIntentActivities(
                                    Intent(Intent.ACTION_MAIN)
                                        .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                                        .setPackage(pi.packageName),
                                    0,
                                )
                                .isNotEmpty()
                    }
                    .getOrDefault(true)
            }
            .map { it.packageName }
            .toSet()
    }
}
