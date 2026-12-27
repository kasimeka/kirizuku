package moe.shizuku.manager.ext.ui.applist

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.ui.AppListAction
import moe.shizuku.manager.ext.ui.AppListEvent
import moe.shizuku.manager.ext.ui.AppListState
import moe.shizuku.manager.ext.ui.AppListStates
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.ext.ui.UiAction
import moe.shizuku.manager.manage.AppStateChanges
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.BarSearchToggle
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.PinAppButton
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.component.UserChip
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.filter.DisplayAction
import moe.shizuku.manager.ui.filter.FilterPills
import moe.shizuku.manager.ui.filter.FilterSheet
import moe.shizuku.manager.ui.screen.AppDisplayButton
import moe.shizuku.manager.ui.screen.KeepInPlaceSwitch
import moe.shizuku.manager.ui.selection.SelectionCard
import moe.shizuku.manager.ui.selection.selectionClicks
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.users.ui.PackageChangesEffect
import moe.shizuku.manager.users.ui.rowKey

@Composable
internal fun AppListContent(view: AppListView, bottomPadding: Dp, onEvent: (AppListEvent) -> Unit) {
    val holder = view.holder
    ReloadEffects(holder)
    val isLoading = holder.apps == null || view.node.loading
    Column(Modifier.fillMaxSize()) {
        FilterPills(view.filter)
        ListSearch(
            query = holder.query,
            onQueryChange = { holder.query = it },
            hint = stringResource(R.string.search_apps),
            watchOpen = holder.isSearchOpen,
        )
        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxSize(),
            listState = holder.listState,
            overlay = {
                when {
                    isLoading -> LoadingMessage()
                    view.shown.isEmpty() -> EmptyMessage(stringResource(emptyText(view)))
                }
            },
        ) {
            if (!isLoading) items(view.shown, key = { it.app.rowKey() }) { ListedAppRow(view, it, onEvent) }
        }
    }
    FilterSheet(view.filter, holder.apps.orEmpty())
}

/** On arrival and return, when Android tells of a change, and after kirizuku's own ones, of which it does not. */
@Composable
private fun ReloadEffects(holder: AppListHolder) {
    val context = LocalContext.current
    val ownChanges by AppStateChanges.count.collectAsState()
    var version by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { version++ }
    PackageChangesEffect { version++ }
    LaunchedEffect(holder, version, ownChanges) { holder.load(context) }
}

private fun emptyText(view: AppListView): Int =
    when {
        view.holder.query.isNotBlank() -> R.string.apps_no_match
        view.filter.value.clauses.isNotEmpty() -> R.string.apps_filter_empty
        else -> R.string.apps_empty
    }

@Composable
private fun ListedAppRow(view: AppListView, row: ListedApp, onEvent: (AppListEvent) -> Unit) {
    val node = view.node
    val selection = view.holder.selection
    val label = appLabel(LocalContext.current.packageManager, row.info)
    val isPicked = selection.isSelected(row.app)
    val state = node.stateOf(row.app)
    val switch = node.states as? AppListStates.Switched
    val onSwitch: (() -> Unit)? =
        switch
            ?.takeIf { node.enabled && row.isInstalled }
            ?.let { sides ->
                {
                    val next = if (state == sides.on) sides.off else sides.on
                    onEvent(AppListEvent.Switched(node.id, row.row(label), next.id))
                }
            }
    val onTap: (() -> Unit)? =
        if (node.isClickable) ({ onEvent(AppListEvent.Clicked(node.id, row.row(label))) }) else onSwitch
    val clicks =
        when {
            node.actions.isNotEmpty() -> Modifier.selectionClicks(selection, row.app, onTap ?: {})
            onTap != null -> Modifier.clickable(onClick = onTap)
            else -> Modifier
        }
    SelectionCard(isPicked) {
        SegmentedListItem(
            modifier = clicks,
            focusableOnTelevision = false,
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!LocalWatch.current) {
                        PinAppButton(row.app in view.holder.pinned, onClick = { view.holder.togglePin(row.app) })
                    }
                    AppIcon(row.info)
                }
            },
            headlineContent = { Text(label) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.app.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ListedAppChips(row, node.said(row.app)?.chips.orEmpty())
                }
            },
            trailingContent = {
                if (selection.active) {
                    Checkbox(checked = isPicked, onCheckedChange = null)
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RowActions(node.actions.filter { it.isOnRow && it.isFor(row) }, node.enabled) {
                            onEvent(AppListEvent.Acted(node.id, it.id, listOf(row.row(label))))
                        }
                        if (row.isInstalled) RowState(node.states, state, onSwitch)
                    }
                }
            },
            centerSlots = true,
        )
    }
}

@Composable
private fun RowState(states: AppListStates, state: AppListState?, onSwitch: (() -> Unit)?) {
    when (states) {
        None -> Unit
        is Shown ->
            Text(
                state?.label.orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (state == states.first) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        is Switched ->
            ExpressiveSwitch(
                checked = state == states.on,
                enabled = onSwitch != null,
                onCheckedChange = { onSwitch?.invoke() },
            )
    }
}

@Composable
private fun RowActions(actions: List<AppListAction>, isEnabled: Boolean, onAction: (AppListAction) -> Unit) {
    actions.forEach { action ->
        val icon = action.icon
        if (icon == null) {
            PillButtonQuiet(onClick = { onAction(action) }, enabled = isEnabled) { Text(action.label) }
        } else {
            IconAction(IconRegistry.resolve(icon), contentDescription = action.label, enabled = isEnabled) {
                onAction(action)
            }
        }
    }
}

/**
 * What kirizuku knows of the app, looking as it does on the Apps tab, then what the extension adds in grey. The most
 * common kind, a user's own app in the user kirizuku runs for, goes without a word.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListedAppChips(row: ListedApp, extra: List<String>) {
    val facts = factChips(row)
    if (facts.isEmpty() && extra.isEmpty() && row.app.isOwn()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        facts.forEach { (text, emphasis) -> StatusChip(stringResource(text), emphasis = emphasis) }
        UserChip(row.app.user)
        extra.forEach { StatusChip(it) }
    }
}

internal fun factChips(row: ListedApp): List<Pair<Int, ChipEmphasis>> {
    val info = row.info.applicationInfo
    if (!row.isInstalled || info == null) return listOf(R.string.uninstalled to ChipEmphasis.SOFT)
    return listOfNotNull(
        (R.string.system to ChipEmphasis.NONE).takeIf { info.flags and ApplicationInfo.FLAG_SYSTEM != 0 },
        when {
            !info.enabled -> R.string.disabled to ChipEmphasis.SOFT
            info.flags and ApplicationInfo.FLAG_SUSPENDED != 0 -> R.string.manage_status_suspended to ChipEmphasis.SOFT
            else -> null
        },
    )
}

/** The list's part of the top bar: its order, and what else changes how it looks. */
@Composable
internal fun AppListDisplayButton(view: AppListView) {
    AppDisplayButton(view.holder.sort) {
        if (view.node.states != AppListStates.None) KeepInPlaceSwitch(view.holder.sort)
        if (view.holder.pinned.isNotEmpty()) {
            DisplayAction(stringResource(R.string.labs_clear_pins), view.holder::clearPins)
        }
    }
}

@Composable
internal fun appListSearchToggle(view: AppListView): BarSearchToggle =
    BarSearchToggle(
        open = view.holder.isSearchOpen,
        onOpenChange = {
            view.holder.isSearchOpen = it
            if (!it) view.holder.query = ""
        },
        contentDescription = stringResource(R.string.search_apps),
    )

/** The actions that are for any of the picked rows, each with how many it will change. */
@Composable
internal fun appListActions(view: AppListView): List<UiAction> {
    val targets = view.targets()
    return view.node.actions.mapNotNull { action ->
        val count = targets.count(action::isFor)
        if (count == 0) return@mapNotNull null
        UiAction(
            id = action.id,
            label = stringResource(R.string.selection_action, action.label, count),
            icon = action.icon.orEmpty(),
            enabled = view.node.enabled,
        )
    }
}

/** One event with every picked app that the action is for; picking is over then. */
internal fun AppListView.actOnPicked(actionId: String, label: (ListedApp) -> String): AppListEvent? {
    val action = node.actions.firstOrNull { it.id == actionId } ?: return null
    val apps = targets().filter(action::isFor).map { it.row(label(it)) }
    holder.selection.clear()
    return AppListEvent.Acted(node.id, action.id, apps).takeIf { apps.isNotEmpty() }
}
