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
        ALL -> R.string.all
        USER -> R.string.user
        SYSTEM -> R.string.system
        DISABLED -> R.string.disabled
        HIDDEN -> R.string.hidden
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
            ALL -> apps.size
            USER -> user.size
            SYSTEM -> system.size
            DISABLED -> disabled.size
            HIDDEN -> hidden.size
        }

    fun select(filter: ManageFilter, hidden: Set<String>): List<PackageInfo> =
        when (filter) {
            ALL -> apps
            USER -> apps.filter { it.packageName in user }
            SYSTEM -> apps.filter { it.packageName in system }
            DISABLED -> apps.filter { it.packageName in disabled }
            HIDDEN -> apps.filter { it.packageName in hidden }
        }
}
