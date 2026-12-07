package moe.shizuku.manager.ui.component

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R

/** The label, or the package name when there is no application record to read one from. */
fun appLabel(pm: PackageManager, pi: PackageInfo): String =
    runCatching { pi.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: pi.packageName

/** A label that does not fit shrinks rather than wrapping into a column of letters. */
@Composable
fun AppFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    // False in a scrolling row, where chips hug their text instead of sharing the width.
    fill: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        modifier =
            modifier
                .heightIn(min = 34.dp)
                .clip(MaterialTheme.shapes.large)
                .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border =
            BorderStroke(
                1.dp,
                if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
            ),
    ) {
        Row(
            modifier =
                if (fill) {
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp)
                } else {
                    Modifier.padding(horizontal = 12.dp)
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoSizeText(
                text = label,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                color =
                    if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                fillWidth = fill,
            )
            // Only the chosen filter shows its count, leaving the others room to stay whole.
            if (selected) {
                Spacer(modifier = Modifier.width(6.dp))
                CountBadge(count)
            }
        }
    }
}

@Composable
private fun CountBadge(count: Int) {
    Box(
        modifier =
            Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.primary)
                .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            count.toString(),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

enum class ChipEmphasis {
    NONE,
    SOFT,
    WARN,
    SYSTEM,
    USER,
    HIDDEN,
}

private val ChipPadding = 8.dp

/** Every app status chip label except "removed", a sentence that would stretch every chip to fit one gone app. */
val AppStatusLabels =
    listOf(
        R.string.system,
        R.string.user,
        R.string.manage_status_suspended,
        R.string.disabled,
        R.string.hidden,
    )

val ActivityStatusLabels =
    listOf(
        R.string.activities_launcher,
        R.string.activities_exported,
        R.string.activities_not_exported,
    )

/** The longest translated label in [labels], so a column of chips lines up. */
@Composable
fun statusChipMinWidth(labels: List<Int>): Dp {
    val resources = LocalResources.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall
    val density = LocalDensity.current

    return remember(labels, resources, measurer, style, density) {
        val widest = labels.maxOf { id ->
            measurer.measure(AnnotatedString(resources.getString(id)), style).size.width
        }

        with(density) { widest.toDp() } + ChipPadding * 2
    }
}

// Not in the scheme: its red means "wrong", and these are facts. Alpha in the literal tints whatever is behind.
private val ChipRedSurface = Color(0x4DFF5252)
private val ChipRedLabel = Color(0xFFFFDAD6)
private val ChipGreenSurface = Color(0x4D2E7D32)
private val ChipGreenLabel = Color(0xFFD7F5D9)
private val ChipBrownSurface = Color(0x4DD7A87E)
private val ChipBrownLabel = Color(0xFFF2DCC8)

@Composable
fun StatusChip(
    text: String,
    modifier: Modifier = Modifier,
    emphasis: ChipEmphasis = ChipEmphasis.NONE,
    /** From [statusChipMinWidth]; null sizes the chip to its text. */
    minWidth: Dp? = null,
) {
    val colors = MaterialTheme.colorScheme
    val (container, content) =
        when (emphasis) {
            ChipEmphasis.NONE -> colors.surfaceContainerHighest to colors.onSurfaceVariant
            ChipEmphasis.SOFT -> colors.secondaryContainer to colors.onSecondaryContainer
            ChipEmphasis.WARN -> colors.errorContainer to colors.onErrorContainer
            ChipEmphasis.SYSTEM -> ChipRedSurface to ChipRedLabel
            ChipEmphasis.USER -> ChipGreenSurface to ChipGreenLabel
            ChipEmphasis.HIDDEN -> ChipBrownSurface to ChipBrownLabel
        }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        textAlign = TextAlign.Center,
        color = content,
        modifier =
            modifier
                .then(if (minWidth != null) Modifier.widthIn(min = minWidth) else Modifier)
                .clip(MaterialTheme.shapes.small)
                .background(container)
                .padding(horizontal = ChipPadding, vertical = 3.dp),
    )
}

/** Toggles the process rows, so no chevron has to shift the row's layout. */
@Composable
fun ProcessCountChip(
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text =
                if (expanded) stringResource(R.string.hide)
                else pluralStringResource(R.plurals.apps_processes_count, count, count),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** Always the kind (system or user), then the most actionable state, then a one-time grant. */
private fun appStatusChips(
    pi: PackageInfo,
    hidden: Boolean,
    removed: Boolean,
    oneTime: Boolean,
): List<Pair<Int, ChipEmphasis>> {
    val ai = pi.applicationInfo
    if (removed || ai == null) {
        return listOf(R.string.manage_status_removed to ChipEmphasis.WARN)
    }

    val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
    val chips =
        mutableListOf(
            (if (system) R.string.system else R.string.user) to if (system) ChipEmphasis.SYSTEM else ChipEmphasis.USER
        )
    val flags = ai.flags
    when {
        flags and ApplicationInfo.FLAG_SUSPENDED != 0 -> chips += R.string.manage_status_suspended to ChipEmphasis.SOFT

        !ai.enabled -> chips += R.string.disabled to ChipEmphasis.SOFT

        hidden -> chips += R.string.hidden to ChipEmphasis.HIDDEN
    }
    if (oneTime) chips += R.string.apps_status_one_time to ChipEmphasis.SOFT
    return chips
}

/** Sized to their words: there is no column of them to line up. */
@Composable
fun AppStatusChips(
    pi: PackageInfo,
    hidden: Boolean,
    modifier: Modifier = Modifier,
    removed: Boolean = false,
    oneTime: Boolean = false,
) {
    val chips = appStatusChips(pi, hidden, removed, oneTime)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ChipGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { (label, emphasis) ->
            StatusChip(stringResource(label), emphasis = emphasis)
        }
    }
}

private val ChipGap = 4.dp

/** The package name, which gives way with an ellipsis, then [content]. */
@Composable
fun AppRowLine(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        content()
    }
}

@Composable
fun CenteredMessage(content: @Composable ColumnScope.() -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

@Composable
fun AppIcon(pi: PackageInfo) {
    val context = LocalContext.current
    val icon =
        remember(pi.packageName) {
            runCatching { pi.applicationInfo!!.loadIcon(context.packageManager) }.getOrNull()
        }
    AppIcon(icon)
}

@Composable
fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val icon =
        remember(packageName) {
            runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
        }
    AppIcon(icon)
}

@Composable
private fun AppIcon(drawable: android.graphics.drawable.Drawable?) {
    val bitmap by
        produceState<ImageBitmap?>(null, drawable) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching { drawable?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull()
                }
        }
    if (bitmap != null) {
        Image(bitmap = bitmap!!, contentDescription = null, modifier = Modifier.size(40.dp))
    } else {
        Spacer(modifier = Modifier.size(40.dp))
    }
}
