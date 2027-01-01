package moe.shizuku.manager.users

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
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

        Log.event(ShellEvent(PACKAGES_FROM_APP))

        return runCatching { context.packageManager.getInstalledPackages(flags) }
            .onFailure { Log.event(ShellEvent(PACKAGES_FAILED, error = ErrorClass.of(it))) }
            .getOrDefault(emptyList())
    }

    fun one(context: Context, app: UserPackage, flags: Int): PackageInfo? =
        ShizukuSystemApis.getPackageInfoAsShell(app.packageName, flags.toLong(), app.user.value)
            ?: local(context, app, flags)

    /** As [one], telling "not there", a success without a record, from "nobody could be asked". */
    fun query(context: Context, app: UserPackage, flags: Int): Result<PackageInfo?> {
        val answer = ShizukuSystemApis.queryPackageInfoAsShell(app.packageName, flags.toLong(), app.user.value)
        if (answer.getOrNull() != null) return answer
        return local(context, app, flags)?.let { Result.success(it) } ?: answer
    }

    /** This app's own package manager, which sees only this user's copies: null for another user's. */
    fun local(context: Context, app: UserPackage, flags: Int): PackageInfo? =
        if (app.isOwn()) {
            runCatching { context.packageManager.getPackageInfo(app.packageName, flags) }.getOrNull()
        } else {
            null
        }

    /**
     * Without a shell: this app's own package manager, which may not see the package and then says no. Null when the
     * question failed, which each list counts its own way.
     */
    fun launchableLocally(pm: PackageManager, packageName: String): Boolean? =
        runCatching {
                pm.getLaunchIntentForPackage(packageName) != null ||
                    pm.queryIntentActivities(
                            Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                                .setPackage(packageName),
                            0,
                        )
                        .isNotEmpty()
            }
            .getOrNull()

    private val LauncherCategories =
        listOf(
            "android.intent.category.LAUNCHER",
            "android.intent.category.LEANBACK_LAUNCHER",
        )

    /**
     * What each of [users] can launch, without those whose query failed: all of them without a shell, and a profile
     * whose owner blocks debugging. `getLaunchIntentForPackage` is blind to invisible packages, which would read as
     * hidden.
     */
    fun launchableByUser(users: Collection<UserId>): Map<UserId, Set<String>> =
        users.mapNotNull { user -> launchableFor(user)?.let { user to it } }.toMap()

    /** Always with `--user`: without it the query answers for the foreground user, not this app's when in a profile. */
    private fun launchableFor(user: UserId): Set<String>? {
        if (!ShizukuStateMachine.isRunning()) return null

        val found = mutableSetOf<String>()
        LauncherCategories.forEach { category ->
            val command =
                "cmd package query-activities --brief ${user.shellArg()} -a android.intent.action.MAIN -c $category"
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

    /** By package: a list spanning users asks each user's launcher, so a work-only app is not read as hidden. */
    fun launcherless(context: Context, apps: List<PackageInfo>): Set<String> {
        val copies = apps.map { it.userPackageOrOwn() }
        val launchable = launchableByUser(copies.mapTo(mutableSetOf()) { it.user })
        if (launchable.isNotEmpty()) return launcherlessAmong(copies, launchable)

        val pm = context.packageManager
        // A failed question is not read as hidden.
        return apps.filter { launchableLocally(pm, it.packageName) == false }.map { it.packageName }.toSet()
    }
}

/**
 * The packages that no user can launch, of those that a user with an answer in [launchable] has: an app that only an
 * unanswered user has is not read as hidden.
 */
internal fun launcherlessAmong(copies: List<UserPackage>, launchable: Map<UserId, Set<String>>): Set<String> {
    val launched = launchable.values.flatMapTo(HashSet()) { it }
    return copies.filter { it.user in launchable }.mapTo(HashSet()) { it.packageName } - launched
}
