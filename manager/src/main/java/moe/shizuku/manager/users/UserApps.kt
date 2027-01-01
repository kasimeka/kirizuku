package moe.shizuku.manager.users

import android.content.Context
import android.content.pm.PackageInfo
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis

/**
 * Each copy keyed by the user it was listed for, the first of a package listed twice kept. A listing that failed (null)
 * or came back empty, which is how a failed one reads too, is skipped and the other users stay; null when none came
 * back, the caller's cue to fall back.
 */
fun copiesOf(listings: Map<UserId, List<PackageInfo>?>): Map<UserPackage, PackageInfo>? {
    val answered = listings.filterValues { !it.isNullOrEmpty() }
    if (answered.isEmpty()) return null
    val copies = LinkedHashMap<UserPackage, PackageInfo>()
    answered.forEach { (user, packages) ->
        packages.orEmpty().forEach { copies.putIfAbsent(UserPackage(user, it.packageName), it) }
    }
    return copies
}

/** Every user's installed apps, one entry per copy. */
object UserApps {

    /** Every copy that carries application info: [installedCopies] minus copies uninstalled with their data kept. */
    fun installed(context: Context, flags: Int): List<PackageInfo> =
        copiesByUser(context, flags).values.filter { it.applicationInfo != null }

    /** Every user's copies, each with the user it was listed for: see [AppCopy]. */
    fun installedCopies(context: Context, flags: Int): List<AppCopy> =
        copiesByUser(context, flags).map { (app, info) -> AppCopy(app, info) }

    /**
     * Every user's copies by the user each was listed for. The running user's list alone without a shell, or when no
     * user's listing came back.
     */
    private fun copiesByUser(context: Context, flags: Int): Map<UserPackage, PackageInfo> {
        val listings =
            if (ShizukuStateMachine.isRunning()) {
                Users.all().associate {
                    it.id to ShizukuSystemApis.getInstalledPackagesAsShellOrNull(flags.toLong(), it.id.value)
                }
            } else {
                emptyMap()
            }
        return copiesOf(listings)
            ?: InstalledPackages.all(context, flags).associateBy { UserPackage.own(it.packageName) }
    }

    /**
     * Launchable apps of every user, one per package, for settings that apply to every user's copy alike. Without a
     * shell only this user's apps are listed, and checked with its own package manager.
     */
    fun launchablePerPackage(context: Context): List<SharedApp> {
        val all = installed(context, 0)
        val copies = all.map { it.userPackageOrOwn() }
        val launchable = InstalledPackages.launchableByUser(copies.mapTo(mutableSetOf()) { it.user })
        val pm = context.packageManager
        val kept =
            if (launchable.isNotEmpty()) {
                val launcherless = launcherlessAmong(copies, launchable)
                all.filterNot { it.packageName in launcherless }
            } else {
                all.filter { InstalledPackages.launchableLocally(pm, it.packageName) == true }
            }
        return sharedApps(kept, UserId.self())
    }
}
