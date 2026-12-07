package moe.shizuku.manager.ui.screen

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.ui.graphics.vector.ImageVector
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.Signal

/**
 * One switch per app over one state. Autostart is an app op the platform lists in one command; the firewall bit is per
 * package, so that list keeps its own record.
 */
enum class AppToggleFeature(
    @param:StringRes val titleRes: Int,
    val icon: ImageVector,
    /** Null for the two app-op lists. */
    val signal: Signal? = null,
) {
    FIREWALL(R.string.firewall, Icons.Outlined.Shield),
    AUTOSTART(R.string.tab_autostart, Icons.Outlined.RestartAlt),
    HIDE_DEVELOPER_OPTIONS(
        R.string.hide_developer_options,
        Icons.Outlined.DeveloperMode,
        Signal.DEVELOPER_OPTIONS,
    ),
    HIDE_USB_DEBUGGING(
        R.string.hide_usb_debugging,
        Icons.Outlined.Usb,
        Signal.USB_DEBUGGING,
    ),
    HIDE_WIRELESS_DEBUGGING(
        R.string.hide_wireless_debugging,
        Icons.Outlined.WifiOff,
        Signal.WIRELESS_DEBUGGING,
    ),
    HIDE_ACCESSIBILITY(
        R.string.tab_hide_accessibility,
        Icons.Outlined.AccessibilityNew,
        Signal.ACCESSIBILITY,
    ),
    HIDE_PRIVATE_DNS(
        R.string.tab_hide_private_dns,
        Icons.Outlined.Dns,
        Signal.PRIVATE_DNS,
    ),
    HIDE_VPN(
        R.string.tab_hide_vpn,
        Icons.Outlined.VpnKey,
        Signal.VPN,
    );

    /** The firewall's bit is not an app op, so nothing reads this for it. */
    val op: String
        get() = "RUN_ANY_IN_BACKGROUND"

    /** The hiding lists count apps, not blocked ones. */
    @get:StringRes
    val countRes: Int
        get() = if (signal != null) R.string.hiding_hidden_count else R.string.labs_blocked_count

    @get:StringRes
    val emptyRes: Int
        get() = if (signal != null) R.string.hiding_filter_empty else R.string.labs_blocked_empty

    @get:StringRes
    val onLabelRes: Int
        get() = if (signal != null) R.string.hidden else R.string.labs_filter_blocked

    @get:StringRes
    val offLabelRes: Int
        get() = if (signal != null) R.string.hiding_filter_shown else R.string.allowed

    val needsShell: Boolean
        get() = signal != null || this == AUTOSTART
}
