package moe.shizuku.manager.ui.screen

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.annotation.StringRes
import moe.shizuku.manager.R

enum class ManageFilter {
    ALL,
    USER,
    SYSTEM,

    /** Disabled with the package manager, or suspended. */
    DISABLED,

    /** No launcher entry, as on the Apps tab. */
    HIDDEN,
}

@StringRes
internal fun ManageFilter.labelRes(): Int =
    when (this) {
        ManageFilter.ALL -> R.string.all
        ManageFilter.USER -> R.string.user
        ManageFilter.SYSTEM -> R.string.system
        ManageFilter.DISABLED -> R.string.disabled
        ManageFilter.HIDDEN -> R.string.hidden
    }

/** An uninstalled app has no application record, so it is neither user nor system and only reachable through All. */
internal class PackageKinds(private val apps: List<PackageInfo>) {
    val system =
        apps
            .filter { (it.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0 }
            .map { it.packageName }
            .toSet()
    val user = apps.filter { it.applicationInfo != null && it.packageName !in system }.map { it.packageName }.toSet()
    val disabled =
        apps
            .filter {
                val ai = it.applicationInfo ?: return@filter false
                !ai.enabled || (ai.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            }
            .map { it.packageName }
            .toSet()

    fun count(filter: ManageFilter, hidden: Set<String>): Int =
        when (filter) {
            ManageFilter.ALL -> apps.size
            ManageFilter.USER -> user.size
            ManageFilter.SYSTEM -> system.size
            ManageFilter.DISABLED -> disabled.size
            ManageFilter.HIDDEN -> hidden.size
        }

    fun select(filter: ManageFilter, hidden: Set<String>): List<PackageInfo> =
        when (filter) {
            ManageFilter.ALL -> apps
            ManageFilter.USER -> apps.filter { it.packageName in user }
            ManageFilter.SYSTEM -> apps.filter { it.packageName in system }
            ManageFilter.DISABLED -> apps.filter { it.packageName in disabled }
            ManageFilter.HIDDEN -> apps.filter { it.packageName in hidden }
        }
}
