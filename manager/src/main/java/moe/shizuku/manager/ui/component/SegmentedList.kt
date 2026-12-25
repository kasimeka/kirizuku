package moe.shizuku.manager.ui.component

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.theme.LocalAmoledTheme

/** A list drawn as one rounded container with dividers between rows (KernelSU-style "segmented list"). */
@Composable
fun SegmentedColumn(
    modifier: Modifier = Modifier,
    content: @Composable SegmentedColumnScope.() -> Unit,
) {
    SegmentedCard(modifier) {
        val scope = SegmentedColumnScope()
        Column { scope.content() }
    }
}

/** One rounded card; on the pure black theme a hairline outline keeps its shape from vanishing into the page. */
@Composable
fun SegmentedCard(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .then(
                    if (LocalAmoledTheme.current) {
                        Modifier.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            shape = MaterialTheme.shapes.large,
                        )
                    } else {
                        Modifier
                    }
                ),
        shape = MaterialTheme.shapes.large,
        color = color,
        content = content,
    )
}

class SegmentedColumnScope {
    private var count = 0

    // Named after LazyListScope.item, which it mirrors.
    @Suppress("ComposableNaming")
    @Composable
    fun item(content: @Composable () -> Unit) {
        if (count > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        count++
        content()
    }
}

@Composable
fun SegmentedListItem(
    modifier: Modifier = Modifier,
    headlineContent: @Composable () -> Unit,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    // False for a row with its own focus stop (a clickable [modifier], a switch), which an outer TV stop would block.
    focusableOnTelevision: Boolean = true,
    enabled: Boolean = true,
    // Material aligns leading/trailing slots with the headline once the supporting text wraps; this centres them.
    centerSlots: Boolean = false,
    switchState: Boolean? = null,
    switchEnabled: Boolean = true,
    onSwitchChange: ((Boolean) -> Unit)? = null,
) {
    val dimmed = if (enabled) modifier else modifier.alpha(0.45f)

    // The row toggles and the switch is decoration, hidden from accessibility so the row is read once with its state.
    // [switchEnabled] gates the row's click too, so a greyed switch cannot be flipped by tapping beside it.
    // A row with its own [onClick] keeps it, and the switch becomes a separate control.
    val toggle =
        if (switchState != null && onSwitchChange != null && switchEnabled) {
            { onSwitchChange(!switchState) }
        } else null
    val switchSeparate = onClick != null && toggle != null
    val rowClick = onClick ?: toggle
    val stateText =
        if (switchState != null && !switchSeparate) {
            stringResource(if (switchState) R.string.on else R.string.off)
        } else null

    // On a TV even an inert row takes focus, so the D-pad can walk a read-only list. The no-outline mark goes only on
    // a row that is itself focused; otherwise it would hide its switch's outline.
    val focusShape = dimmed.televisionFocusShape(null)
    val clickable =
        when {
            rowClick != null -> focusShape.clickable(enabled = enabled, onClick = rowClick).withState(stateText)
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

private fun Modifier.withState(stateText: String?): Modifier =
    if (stateText == null) this else semantics { stateDescription = stateText }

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
