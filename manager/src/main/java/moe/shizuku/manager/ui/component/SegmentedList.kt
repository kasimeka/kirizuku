package moe.shizuku.manager.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.ui.theme.LocalAmoledTheme

/** Rows that belong together: Material's segmented list, and on pure black one outlined card with dividers. */
// Inline, so that a state read in [content] runs the whole list again and its rows are counted anew.
@Composable
inline fun SegmentedColumn(
    modifier: Modifier = Modifier,
    content: @Composable SegmentedColumnScope.() -> Unit,
) {
    val scope = SegmentedColumnScope()
    scope.content()
    SegmentedRows(scope.rows, modifier)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@PublishedApi
@Composable
internal fun SegmentedRows(rows: List<@Composable () -> Unit>, modifier: Modifier) {
    if (LocalAmoledTheme.current) {
        SegmentedCard(modifier) {
            Column {
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    row()
                }
            }
        }
    } else {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            rows.forEachIndexed { index, row ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ListItemDefaults.segmentedShapes(index, rows.size).shape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    content = row,
                )
            }
        }
    }
}

/** What tells a black card, menu or dialog from the black page behind it; none on the other themes. */
@Composable
internal fun blackThemeOutline(): BorderStroke? =
    if (LocalAmoledTheme.current) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null

/** [blackThemeOutline] for a panel against the screen's start: only the side that faces the page. */
@Composable
internal fun Modifier.blackThemeEndEdge(): Modifier {
    val outline = blackThemeOutline() ?: return this
    return drawWithContent {
        drawContent()
        val width = outline.width.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - width / 2 else width / 2
        drawLine(outline.brush, Offset(x, 0f), Offset(x, size.height), width)
    }
}

/**
 * One rounded card; on the pure black theme a hairline outline keeps its shape from vanishing into the page.
 * [interaction] is what the whole card answers to, inside its shape.
 */
@Composable
fun SegmentedCard(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    interaction: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    Surface(
        modifier = modifier.fillMaxWidth().clip(shape).then(interaction),
        shape = shape,
        color = color,
        border = blackThemeOutline(),
        content = content,
    )
}

class SegmentedColumnScope {
    @PublishedApi internal val rows = mutableListOf<@Composable () -> Unit>()

    fun item(content: @Composable () -> Unit) {
        rows += content
    }
}

/** A long press on a row, with what it does for those who cannot see the row react. */
data class RowLongPress(val label: String, val onLongPress: () -> Unit)

@Composable
fun SegmentedListItem(
    modifier: Modifier = Modifier,
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    longPress: RowLongPress? = null,
    /** Whether the row is among those picked, on a list that picks rows. */
    selected: Boolean? = null,
    // False for a row with its own focus stop (a clickable [modifier], a switch), which an outer TV stop would block.
    focusableOnTelevision: Boolean = true,
    enabled: Boolean = true,
    // Material aligns leading/trailing slots with the headline once the supporting text wraps; this centres them.
    centerSlots: Boolean = false,
    switchState: Boolean? = null,
    switchEnabled: Boolean = true,
    onSwitchChange: ((Boolean) -> Unit)? = null,
) {
    val dimmed = if (enabled) modifier else modifier.alpha(DISABLED_ALPHA)

    // The row toggles and the switch is decoration, hidden from accessibility so the row is read once with its state.
    // [switchEnabled] gates the row's click too, so a greyed switch cannot be flipped by tapping beside it.
    // A row with its own [onClick] keeps it, and the switch becomes a separate control.
    val toggle =
        if (switchState != null && onSwitchChange != null && switchEnabled) {
            { onSwitchChange(!switchState) }
        } else null
    val switchSeparate = onClick != null && toggle != null
    // On a TV even an inert row takes focus, so the D-pad can walk a read-only list. The no-outline mark goes only on
    // a row that is itself focused; otherwise it would hide its switch's outline.
    val focusShape = dimmed.televisionFocusShape(null)
    val clickable =
        when {
            onClick != null || longPress != null ->
                focusShape
                    .combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onLongClickLabel = longPress?.label,
                        onLongClick = longPress?.onLongPress,
                        onClick = { (onClick ?: toggle)?.invoke() },
                    )
                    .withSelection(selected)
            toggle != null && switchState != null ->
                focusShape.toggleable(switchState, enabled, Role.Switch) { toggle() }
            focusableOnTelevision -> focusShape.televisionFocusableRow()
            else -> dimmed
        }

    val resolvedTrailing: (@Composable () -> Unit)? =
        if (switchState != null) {
            { RowSwitch(switchState, switchEnabled, onSwitchChange.takeIf { switchSeparate }) }
        } else trailingContent

    if (centerSlots) {
        CenteredSlotsRow(clickable, headlineContent, supportingContent, leadingContent, resolvedTrailing)
    } else {
        ListItem(
            modifier = clickable,
            content = headlineContent,
            supportingContent = supportingContent,
            leadingContent = leadingContent,
            trailingContent = resolvedTrailing,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Without [onCheckedChange] the switch is decoration for a row that toggles, so it is hidden from accessibility. */
@Composable
internal fun RowSwitch(checked: Boolean, enabled: Boolean, onCheckedChange: ((Boolean) -> Unit)?) {
    if (onCheckedChange != null) {
        ExpressiveSwitch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    } else {
        Box(modifier = Modifier.clearAndSetSemantics {}) {
            ExpressiveSwitch(checked = checked, enabled = enabled, onCheckedChange = null)
        }
    }
}

private fun Modifier.withSelection(selected: Boolean?): Modifier =
    if (selected == null) this else semantics { this.selected = selected }

/** Material's for what cannot be used. */
private const val DISABLED_ALPHA = 0.38f

/** Supplies the typography [ListItem] would have. */
@Composable
private fun CenteredSlotsRow(
    modifier: Modifier,
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)?,
    leadingContent: (@Composable () -> Unit)?,
    trailingContent: (@Composable () -> Unit)?,
) {
    Row(
        modifier =
            modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            leadingContent()
            Spacer(modifier = Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            CompositionLocalProvider(
                LocalTextStyle provides MaterialTheme.typography.bodyLarge,
                LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            ) {
                headlineContent()
            }

            if (supportingContent != null) {
                CompositionLocalProvider(
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                    LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    supportingContent()
                }
            }
        }
        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(16.dp))
            trailingContent()
        }
    }
}
