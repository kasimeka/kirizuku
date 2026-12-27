package moe.shizuku.manager.ext.ui.applist

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import moe.shizuku.manager.ext.ui.AppListAction
import moe.shizuku.manager.ext.ui.AppListApp
import moe.shizuku.manager.ext.ui.AppListKey
import moe.shizuku.manager.ext.ui.AppListRow
import moe.shizuku.manager.ext.ui.AppListState
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ui.screen.AppKind
import moe.shizuku.manager.ui.screen.SortOrder
import moe.shizuku.manager.ui.screen.kinds
import moe.shizuku.manager.ui.screen.sortedForDisplay
import moe.shizuku.manager.users.AppCopy
import moe.shizuku.manager.users.UserPackage

/** One row of a `ui.app_list`. */
internal data class ListedApp(val app: UserPackage, val info: PackageInfo, val isInstalled: Boolean) {
    fun kinds(launcherless: Set<String>): Set<AppKind> =
        if (isInstalled) info.kinds(launcherless) else setOf(AppKind.UNINSTALLED)

    /** As the extension hears of it. */
    fun row(label: String) = AppListRow(app.listKey(), label, isInstalled)
}

internal fun UserPackage.listKey() = AppListKey(packageName, user.value)

/**
 * The installed copies, and with [showsUninstalled] those that a user has uninstalled while the app itself is still on
 * the phone. One whose data alone was kept cannot be brought back, so it is in no list.
 */
internal fun listedApps(copies: List<AppCopy>, showsUninstalled: Boolean): List<ListedApp> = copies.mapNotNull { copy ->
    val info = copy.info.applicationInfo ?: return@mapNotNull null
    val isInstalled = info.flags and ApplicationInfo.FLAG_INSTALLED != 0
    val isOnPhone = isInstalled || info.sourceDir != null
    ListedApp(copy.app, copy.info, isInstalled).takeIf { isInstalled || (showsUninstalled && isOnPhone) }
}

/** What the extension says of [app], or nothing. */
internal fun UiNode.AppList.said(app: UserPackage): AppListApp? = apps[app.listKey()]

/** Null for a list without states. */
internal fun UiNode.AppList.stateOf(app: UserPackage): AppListState? {
    val all = states.all
    return all.firstOrNull { it.id == said(app)?.stateId } ?: all.firstOrNull()
}

/** The apps that are not in the list's first state. */
internal fun UiNode.AppList.changedApps(rows: List<ListedApp>): Set<UserPackage> {
    val first = states.all.firstOrNull()
    return rows.map { it.app }.filterTo(HashSet()) { stateOf(it) != first }
}

internal fun AppListAction.isFor(row: ListedApp): Boolean =
    when (applies) {
        INSTALLED -> row.isInstalled
        UNINSTALLED -> !row.isInstalled
    }

/** Which rows stand first: pinned ones, then [changed] ones. Both as they were when the list was loaded. */
internal data class RowsFirst(val pinned: Set<UserPackage>, val changed: Set<UserPackage>)

internal fun List<ListedApp>.shownRows(
    query: String,
    order: SortOrder,
    first: RowsFirst,
    label: (ListedApp) -> String,
): List<ListedApp> {
    val wanted = query.trim()
    return filter {
            wanted.isEmpty() ||
                label(it).contains(wanted, ignoreCase = true) ||
                it.app.packageName.contains(wanted, ignoreCase = true)
        }
        .sortedForDisplay(order, { it.info }, label)
        .sortedWith(compareBy({ it.app !in first.pinned }, { it.app !in first.changed }))
}
