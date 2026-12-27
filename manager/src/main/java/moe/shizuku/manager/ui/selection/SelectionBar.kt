package moe.shizuku.manager.ui.selection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.LocalOnSelectedCard
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.theme.LocalWatch

/** A list's selection, kept by the screen; rows enter it with a long press. */
@Stable
class SelectionState<K> {
    var value by mutableStateOf<Selection<K>>(Selection.Off)
        private set

    val active: Boolean
        get() = value is Selection.On

    fun isSelected(key: K): Boolean = key in value.keys

    fun toggle(key: K) {
        value = value.toggled(key)
    }

    fun toggleAllShown(shown: List<K>) {
        value = value.withAllShown(shown)
    }

    fun retain(present: Set<K>) {
        value = value.within(present)
    }

    fun clear() {
        value = Selection.Off
    }

    fun targets(shown: List<K>, pinned: Set<K> = emptySet()): List<K> = value.targets(shown, pinned)
}

@Composable fun <K> rememberSelection(): SelectionState<K> = remember { SelectionState() }

/**
 * The top bar while rows are selected: how many, the cross and Back that end it, select all over [shown], and in
 * [content] what the list does to them, usually [SelectionActions].
 */
@Composable
fun <K> SelectionTopBar(
    selection: SelectionState<K>,
    shown: List<K>,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.batch_selected_count, selection.value.keys.size),
    content: @Composable RowScope.() -> Unit = {},
) {
    BackHandler(onBack = selection::clear)
    val allShown = shown.isNotEmpty() && selection.value.keys.containsAll(shown)
    ScreenTopBar(
        title = BarTitle.Text(title),
        modifier = modifier,
        navigation = BarNavigation.Close(stringResource(R.string.manage_selection_close), selection::clear),
        actions = {
            IconAction(
                Icons.Filled.SelectAll,
                contentDescription =
                    stringResource(if (allShown) R.string.manage_clear_selection else R.string.manage_select_all),
                enabled = shown.isNotEmpty(),
            ) {
                selection.toggleAllShown(shown)
            }
            content()
        },
    )
}

/** One thing a list does to its selected rows. */
class SelectionAction(val label: String, val enabled: Boolean, val onClick: () -> Unit)

/** The list's [actions], each labelled with the [count] of rows it will change: pills, or an overflow on a watch. */
@Composable
fun SelectionActions(count: Int, vararg actions: SelectionAction) {
    if (LocalWatch.current) {
        var open by remember { mutableStateOf(false) }
        IconMenu(
            Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.more_options),
            expanded = open,
            onExpandedChange = { open = it },
        ) {
            actions.forEach { action ->
                MenuItem(
                    stringResource(R.string.selection_action, action.label, count),
                    enabled = action.enabled,
                    onClick = {
                        open = false
                        action.onClick()
                    },
                )
            }
        }
        return
    }
    actions.forEach { action ->
        PillButtonQuiet(
            onClick = action.onClick,
            enabled = action.enabled,
            modifier = Modifier.padding(end = 8.dp),
        ) {
            Text(stringResource(R.string.selection_action, action.label, count))
        }
    }
}

/** A tap ticks the row while selecting and does [onClick] otherwise; a long press starts selecting at it. */
@OptIn(ExperimentalFoundationApi::class)
fun <K> Modifier.selectionClicks(selection: SelectionState<K>, key: K, onClick: () -> Unit = {}): Modifier =
    combinedClickable(
        onClick = { if (selection.active) selection.toggle(key) else onClick() },
        onLongClick = { selection.toggle(key) },
    )

/** A row's card, tinted while it is selected. */
@Composable
fun SelectionCard(selected: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SegmentedCard(
        modifier = modifier,
        color =
            if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        CompositionLocalProvider(LocalOnSelectedCard provides selected, content = content)
    }
}
