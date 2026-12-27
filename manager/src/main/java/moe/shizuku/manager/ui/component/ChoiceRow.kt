package moe.shizuku.manager.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The app's single-choice row: a radio for screen readers and a tint for the eye. [leading] sits after the radio so the
 * radios line up; [enabled] false keeps a stored choice visible without offering it.
 */
// [leading] is an optional icon before the label, not the row's content, so it keeps the name that says where it goes.
@Suppress("ComposableLambdaParameterNaming")
@Composable
fun ChoiceRow(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    supporting: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val alpha = if (enabled) 1f else DISABLED_ALPHA
    val content =
        (if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            })
            .copy(alpha = alpha)
    val container =
        if (selected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1f else DISABLED_CONTAINER_ALPHA)
        } else {
            Color.Transparent
        }

    Row(
        modifier =
            Modifier.fillMaxWidth()
                // Clipped before the click, so the ripple stays inside the rounded container.
                .clip(MaterialTheme.shapes.small)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .background(container)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(modifier = Modifier.width(12.dp))
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = content,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                )
            }
        }
    }
}

/** Material's for what cannot be used: its label, and what the label lies on. */
private const val DISABLED_ALPHA = 0.38f
private const val DISABLED_CONTAINER_ALPHA = 0.12f
