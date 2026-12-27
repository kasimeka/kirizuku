package moe.shizuku.manager.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.theme.LocalWatch

/** Where [WithTooltip] anchors its floating label relative to the button. */
enum class TooltipPlacement {
    Above,
    Below,
}

/** Shows [label] as a floating tooltip when long-pressed or hovered. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WithTooltip(
    label: String,
    modifier: Modifier = Modifier,
    placement: TooltipPlacement = TooltipPlacement.Above,
    content: @Composable () -> Unit,
) {
    val position = if (placement == TooltipPlacement.Below) TooltipAnchorPosition.Below else TooltipAnchorPosition.Above
    Box(modifier = modifier) {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(position),
            tooltip = { PlainTooltip { Text(label) } },
            state = rememberTooltipState(),
            content = content,
        )
    }
}

/** The top bar's way back. */
@Composable
internal fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.navigate_up)
    WithTooltip(label = label, modifier = modifier, placement = TooltipPlacement.Below) {
        IconButton(onClick = onClick) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = label)
        }
    }
}

/** An icon button that opens a menu: the overflow, a sort. The open state is the caller's. */
@Composable
internal fun IconMenu(
    icon: ImageVector,
    contentDescription: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier = modifier) {
        WithTooltip(label = contentDescription, placement = TooltipPlacement.Below) {
            IconButton(onClick = { onExpandedChange(true) }, enabled = enabled) {
                Icon(icon, contentDescription = contentDescription, tint = tint)
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            border = blackThemeOutline(),
            content = content,
        )
    }
}

/** One menu entry, with its icon when it has one. */
@Composable
internal fun MenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = icon?.let { { Icon(it, contentDescription = null) } },
    )
}

/** An icon button that is just its icon. */
@Composable
internal fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    WithTooltip(label = contentDescription, modifier = modifier, placement = TooltipPlacement.Below) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(icon, contentDescription = contentDescription)
        }
    }
}

/** What the bar's leading icon does; a tab root has none. */
internal sealed interface BarNavigation {
    class Back(val onClick: () -> Unit) : BarNavigation

    /** Opens the drawer of places to go to. */
    class Drawer(val onClick: () -> Unit) : BarNavigation

    /** Ends a mode that took the bar over, such as selecting or searching. */
    class Close(val contentDescription: String, val onClick: () -> Unit) : BarNavigation
}

internal sealed interface BarTitle {
    /** [subtitle]: a line under the title, such as how many apps a mode holds. */
    class Text(val title: String, val subtitle: String? = null) : BarTitle

    /** The title gives way to a field while the screen searches. */
    class Search(
        val query: String,
        val onQueryChange: (String) -> Unit,
        val hint: String,
        val modifier: Modifier = Modifier,
    ) : BarTitle
}

/** The list's own on/off, such as a mode's gate. */
internal class BarSwitch(val checked: Boolean, val onCheckedChange: (Boolean) -> Unit, val enabled: Boolean = true)

/** A refresh button, shown on a television only: elsewhere a pull refreshes. */
internal class BarRefresh(val refreshing: Boolean, val onRefresh: () -> Unit)

/** A search toggle, shown on a watch only: elsewhere the search field is always there. */
internal class BarSearchToggle(
    val open: Boolean,
    val onOpenChange: (Boolean) -> Unit,
    val contentDescription: String,
    val enabled: Boolean = true,
)

/**
 * Every screen's top bar, so titles, spacing and the order of the controls are the same everywhere: navigation, title
 * and subtitle, then [refresh], [watchSearch], the screen's own [actions], the list's [switch], [filter], [display],
 * and [overflow] last. A screen fills slots; it never lays out a bar of its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScreenTopBar(
    title: BarTitle,
    modifier: Modifier = Modifier,
    navigation: BarNavigation? = null,
    refresh: BarRefresh? = null,
    watchSearch: BarSearchToggle? = null,
    switch: BarSwitch? = null,
    filter: (@Composable () -> Unit)? = null,
    display: (@Composable () -> Unit)? = null,
    overflow: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val watch = LocalWatch.current
    TopAppBar(
        title = { BarTitleContent(title) },
        modifier = modifier,
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            when (navigation) {
                is BarNavigation.Back -> BackButton(onClick = navigation.onClick)
                is BarNavigation.Drawer ->
                    IconAction(
                        Icons.Filled.Menu,
                        stringResource(R.string.navigation_drawer_open),
                        onClick = navigation.onClick,
                    )
                is BarNavigation.Close ->
                    IconAction(Icons.Filled.Close, navigation.contentDescription, onClick = navigation.onClick)
                null -> Unit
            }
        },
        actions = {
            refresh?.let { TelevisionRefreshButton(it.refreshing, it.onRefresh) }
            if (watch && watchSearch != null) {
                SearchToggleButton(
                    open = watchSearch.open,
                    onOpenChange = watchSearch.onOpenChange,
                    contentDescription = watchSearch.contentDescription,
                    enabled = watchSearch.enabled,
                )
            }
            actions()
            switch?.let {
                ExpressiveSwitch(
                    checked = it.checked,
                    onCheckedChange = it.onCheckedChange,
                    enabled = it.enabled,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            filter?.invoke()
            display?.invoke()
            overflow?.invoke()
        },
    )
}

/** One title style and one subtitle style for every bar, each a single line; a watch takes the title a size down. */
@Composable
private fun BarTitleContent(title: BarTitle) {
    when (title) {
        is BarTitle.Text ->
            Column {
                Text(
                    title.title,
                    style =
                        if (LocalWatch.current) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                title.subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        is BarTitle.Search -> {
            val focusRequester = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
                keyboard?.show()
            }
            TextField(
                value = title.query,
                onValueChange = title.onQueryChange,
                modifier =
                    title.modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .televisionTextInput(TextFieldDefaults.shape),
                placeholder = { Text(title.hint) },
                singleLine = true,
                colors =
                    TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
            )
        }
    }
}
