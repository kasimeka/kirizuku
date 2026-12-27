package moe.shizuku.manager.ui.component

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
import moe.shizuku.manager.R
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.ui.userName
import moe.shizuku.manager.users.userPackage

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

/** The chips that state a fact about an app, tinted outside the scheme: its red means "wrong", and these are facts. */
internal enum class FactChip {
    SYSTEM,
    USER,
    HIDDEN,
}

internal data class ChipTint(val surface: Color, val label: Color)

private const val HALF_LUMINANCE = 0.5f

private const val SELECTED_CHIP_ALPHA = 0.45f

/** Alpha in a surface tints whatever is behind; the label is dark on a light theme and pale on a dark one. */
internal fun factTint(chip: FactChip, dark: Boolean): ChipTint =
    when (chip) {
        FactChip.SYSTEM -> if (dark) SystemTintDark else SystemTintLight
        FactChip.USER -> if (dark) UserTintDark else UserTintLight
        FactChip.HIDDEN -> if (dark) HiddenTintDark else HiddenTintLight
    }

private val SystemTintDark = ChipTint(Color(0x4DFF5252), Color(0xFFFFDAD6))
private val SystemTintLight = ChipTint(Color(0x33FF5252), Color(0xFF8C1D18))
private val UserTintDark = ChipTint(Color(0x4D2E7D32), Color(0xFFD7F5D9))
private val UserTintLight = ChipTint(Color(0x332E7D32), Color(0xFF1B5E20))
private val HiddenTintDark = ChipTint(Color(0x4DD7A87E), Color(0xFFF2DCC8))
private val HiddenTintLight = ChipTint(Color(0x33D7A87E), Color(0xFF5D4037))

/**
 * On a selected row, whose card has the colour of a [ChipEmphasis.SOFT] chip: chips are tinted by the surface there.
 */
internal val LocalOnSelectedCard = staticCompositionLocalOf { false }

enum class ChipEmphasis {
    NONE,
    SOFT,
    WARN,
    SYSTEM,
    USER,
    HIDDEN,
}

@Composable
fun StatusChip(
    text: String,
    modifier: Modifier = Modifier,
    emphasis: ChipEmphasis = NONE,
    /** From [statusChipMinWidth]; null sizes the chip to its text. */
    minWidth: Dp? = null,
) {
    val colors = MaterialTheme.colorScheme
    // Covers light, dark and black themes alike, whichever the setting or the system chose.
    val dark = colors.background.luminance() < HALF_LUMINANCE
    val onSelected = LocalOnSelectedCard.current
    val surfaceTint = colors.surface.copy(alpha = SELECTED_CHIP_ALPHA)
    val (container, content) =
        when (emphasis) {
            NONE if onSelected -> surfaceTint to colors.onSurfaceVariant
            SOFT if onSelected -> surfaceTint to colors.onSurface
            NONE -> colors.surfaceContainerHighest to colors.onSurfaceVariant
            SOFT -> colors.secondaryContainer to colors.onSecondaryContainer
            WARN -> colors.errorContainer to colors.onErrorContainer
            SYSTEM -> factTint(FactChip.SYSTEM, dark).let { it.surface to it.label }
            USER -> factTint(FactChip.USER, dark).let { it.surface to it.label }
            HIDDEN -> factTint(FactChip.HIDDEN, dark).let { it.surface to it.label }
        }
    // A plain chip is as black as the card on the black theme, so it wears the card's outline.
    val outline = if (emphasis == NONE && !onSelected) blackThemeOutline() else null
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        color = content,
        modifier =
            modifier
                .then(if (minWidth != null) Modifier.widthIn(min = minWidth) else Modifier)
                .clip(MaterialTheme.shapes.small)
                .background(container)
                .then(outline?.let { Modifier.border(it, MaterialTheme.shapes.small) } ?: Modifier)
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
                .minimumInteractiveComponentSize()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable(role = Role.Button, onClick = onClick)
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

/** Shows the owning user's name as a chip for copies outside the current user. */
@Composable
fun UserChip(user: UserId, modifier: Modifier = Modifier) {
    if (user == UserId.self()) return
    val known by Users.known.collectAsState()
    StatusChip(userName(user, known[user]?.name), modifier = modifier, emphasis = ChipEmphasis.SOFT)
}

enum class UserChipVisibility {
    Show,
    Hide,
}

/** Sized to their words: there is no column of them to line up. */
@Composable
fun AppStatusChips(
    pi: PackageInfo,
    hidden: Boolean,
    modifier: Modifier = Modifier,
    removed: Boolean = false,
    oneTime: Boolean = false,
    temporaryLabel: String? = null,
    userChip: UserChipVisibility = UserChipVisibility.Show,
) {
    val chips = appStatusChips(pi, hidden, removed, oneTime)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ChipGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (userChip == UserChipVisibility.Show) {
            pi.userPackage()?.let { UserChip(it.user) }
        }
        chips.forEach { (label, emphasis) ->
            StatusChip(stringResource(label), emphasis = emphasis)
        }
        if (temporaryLabel != null) {
            StatusChip(temporaryLabel, emphasis = ChipEmphasis.SOFT)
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

/** Pin/unpin toggle placed to the left of an app icon. */
@Composable
fun PinAppButton(pinned: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(if (pinned) R.string.unpin_app else R.string.pin_app)
    WithTooltip(label = label, modifier = modifier) {
        if (pinned) {
            FilledTonalIconButton(
                onClick = onClick,
                colors =
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Icon(Icons.Outlined.PushPin, contentDescription = label)
            }
        } else {
            IconButton(onClick = onClick) {
                Icon(
                    Icons.Outlined.PushPin,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
