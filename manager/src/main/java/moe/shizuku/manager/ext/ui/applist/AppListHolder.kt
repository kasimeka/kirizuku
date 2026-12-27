package moe.shizuku.manager.ext.ui.applist

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.manage.PinnedApps
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.warmAppLabels
import moe.shizuku.manager.ui.filter.FilterField
import moe.shizuku.manager.ui.filter.FilterFields
import moe.shizuku.manager.ui.filter.ListFilterPreferences
import moe.shizuku.manager.ui.filter.ListFilterState
import moe.shizuku.manager.ui.filter.STATE_FIELD
import moe.shizuku.manager.ui.filter.StoredForm
import moe.shizuku.manager.ui.filter.StoredListFilter
import moe.shizuku.manager.ui.screen.AppSortPreferences
import moe.shizuku.manager.ui.screen.AppSortState
import moe.shizuku.manager.ui.screen.KIND_DEFAULT
import moe.shizuku.manager.ui.screen.KIND_DEFAULT_WITH_UNINSTALLED
import moe.shizuku.manager.ui.screen.SortOrder
import moe.shizuku.manager.ui.screen.kindField
import moe.shizuku.manager.ui.selection.SelectionState
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.ui.ownUserDefault
import moe.shizuku.manager.users.ui.rememberUserField

private fun listKeys(extension: ExtensionId) = "ext:${extension.value}:"

/** For an extension that is gone. */
internal fun forgetAppLists(extension: ExtensionId) {
    ListFilterPreferences.forgetAll(listKeys(extension))
    AppSortPreferences.forgetAll(listKeys(extension))
}

/** The app lists that a screen has shown, by id, each as the user left it while another tab was in front. */
@Stable
internal class AppLists(private val extension: ExtensionId) {
    private val holders = HashMap<String, AppListHolder>()

    fun of(node: UiNode.AppList): AppListHolder =
        holders.getOrPut(node.id) { AppListHolder(listKeys(extension) + node.id, node.showsUninstalled) }
}

/** What the user made of one list, and its apps. None of it reaches the extension. */
@Stable
internal class AppListHolder(key: String, private val showsUninstalled: Boolean) {
    private val defaults = (if (showsUninstalled) KIND_DEFAULT_WITH_UNINSTALLED else KIND_DEFAULT) + ownUserDefault()
    val storedFilter = StoredListFilter(key, ListFilterPreferences.filter(key, defaults))
    val sort =
        AppSortState(key, AppSortPreferences.order(key, SortOrder.ALPHABETICAL), AppSortPreferences.keepInPlace(key))
    val selection = SelectionState<UserPackage>()
    val listState = LazyListState()
    var query by mutableStateOf("")
    var isSearchOpen by mutableStateOf(false)

    /** Null until they are loaded. */
    var apps by mutableStateOf<List<ListedApp>?>(null)
        private set

    var launcherless by mutableStateOf<Set<String>>(emptySet())
        private set

    var pinned by mutableStateOf(PinnedApps.all())
        private set

    /** [pinned] when the apps were loaded: rows sort by it, so pinning one leaves it under the finger. */
    var pinnedAtLoad by mutableStateOf(pinned)
        private set

    suspend fun load(context: Context) {
        val flags = if (showsUninstalled) PackageManager.MATCH_UNINSTALLED_PACKAGES else 0
        val loaded =
            withContext(Dispatchers.IO) { listedApps(UserApps.installedCopies(context, flags), showsUninstalled) }
        warmAppLabels(context.packageManager, loaded.map { it.info })
        apps = loaded
        selection.retain(loaded.mapTo(HashSet()) { it.app })
        pinned = PinnedApps.all()
        pinnedAtLoad = pinned
        launcherless =
            withContext(Dispatchers.IO) {
                InstalledPackages.launcherless(context, loaded.filter { it.isInstalled }.map { it.info })
            }
    }

    fun togglePin(app: UserPackage) {
        pinned = if (PinnedApps.toggle(app)) pinned + app else pinned - app
    }

    fun clearPins() {
        PinnedApps.clear()
        pinned = emptySet()
        pinnedAtLoad = emptySet()
    }
}

/** A list as it is on screen now. */
internal class AppListView(
    val node: UiNode.AppList,
    val holder: AppListHolder,
    val filter: ListFilterState<ListedApp>,
    val shown: List<ListedApp>,
) {
    /** The picked rows that an action may change; a pinned app is left alone by what changes several. */
    fun targets(): List<ListedApp> {
        val picked = holder.selection.targets(shown.map { it.app }, holder.pinned).toSet()
        return shown.filter { it.app in picked }
    }
}

@Composable
internal fun rememberAppListView(node: UiNode.AppList, holder: AppListHolder): AppListView {
    val pm = LocalContext.current.packageManager
    val apps = holder.apps.orEmpty()
    val rowUsers = remember(apps) { apps.mapTo(HashSet()) { it.app.user } }
    val fields =
        listOfNotNull(
            rememberUserField(rowUsers) { row: ListedApp -> row.app.user },
            kindField(node.showsUninstalled) { row: ListedApp -> row.kinds(holder.launcherless) },
            appStateField(node),
        )
    val filter = ListFilterState(holder.storedFilter, FilterFields(fields))
    // As they were when the list was loaded, so that a switched row stays under the finger.
    val changed = remember(apps, node.loading) { node.changedApps(apps) }
    val first = RowsFirst(holder.pinnedAtLoad, if (holder.sort.keepInPlace) emptySet() else changed)
    val shown =
        remember(
            apps,
            node.apps,
            node.states,
            holder.launcherless,
            holder.query,
            holder.sort.order,
            filter.value,
            first,
        ) {
            apps.filter(filter::matches).shownRows(holder.query, holder.sort.order, first) { appLabel(pm, it.info) }
        }
    return AppListView(node, holder, filter, shown)
}

/** Null where there is nothing to choose between. */
private fun appStateField(node: UiNode.AppList): FilterField<ListedApp, String>? {
    val states = node.states.all.associateBy { it.id }
    if (states.size < 2) return null
    return FilterField(
        id = STATE_FIELD,
        label = R.string.activities_detail_state,
        facet = { row -> setOfNotNull(node.stateOf(row.app)?.id) },
        stored = StoredForm({ it }, { stored -> stored.takeIf(states::containsKey) }),
        valueLabel = { states[it]?.label ?: it },
        known = states.keys.toList(),
    )
}
