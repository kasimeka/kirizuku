package moe.shizuku.manager.ui.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import moe.shizuku.manager.ui.theme.LocalTelevision

/**
 * Material 3's switch with a thumb icon, in one place so every switch looks the same. [focusableWhenDisabled] keeps a
 * TV's focus on a switch disabled for a moment while its change runs.
 */
@Composable
fun ExpressiveSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusableWhenDisabled: Boolean = false,
    colors: SwitchColors = SwitchDefaults.colors(),
) {
    val steadyFocus = focusableWhenDisabled && onCheckedChange != null && LocalTelevision.current
    val toggle =
        if (steadyFocus) {
            val interactions = remember { MutableInteractionSource() }
            Modifier.toggleable(
                    value = checked,
                    interactionSource = interactions,
                    indication = ripple(),
                    role = Role.Switch,
                    onValueChange = { if (enabled) onCheckedChange?.invoke(it) },
                )
                .semantics { if (!enabled) disabled() }
        } else {
            Modifier
        }
    Switch(
        checked = checked,
        onCheckedChange = if (steadyFocus) null else onCheckedChange,
        modifier = modifier.then(toggle),
        enabled = enabled,
        colors = colors,
        thumbContent = {
            Icon(
                imageVector = if (checked) Icons.Rounded.Check else Icons.Rounded.Remove,
                contentDescription = null,
                modifier = Modifier.size(SwitchDefaults.IconSize),
            )
        },
    )
}
