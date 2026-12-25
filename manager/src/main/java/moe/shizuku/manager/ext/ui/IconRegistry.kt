package moe.shizuku.manager.ext.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.ScreenLockLandscape
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.vendoredIcon
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.vector.ImageVector
import moe.shizuku.manager.R

/** Closed lookup table mapping Lua icon and drawable names to Kirizuku's vendored resources. */
object IconRegistry {
    private val DRAWABLES: Map<String, Int> =
        mapOf(
            "ic_tile_autostart" to R.drawable.ic_tile_autostart,
            "ic_tile_developer_options" to R.drawable.ic_tile_developer_options,
            "ic_tile_firewall" to R.drawable.ic_tile_firewall,
            "ic_tile_force_dark" to R.drawable.ic_tile_force_dark,
            "ic_tile_hiding" to R.drawable.ic_tile_hiding,
            "ic_tile_service" to R.drawable.ic_tile_service,
            "ic_tile_usb_debugging" to R.drawable.ic_tile_usb_debugging,
            "ic_tile_watchdog" to R.drawable.ic_tile_watchdog,
            "ic_tile_wireless_debugging" to R.drawable.ic_tile_wireless_debugging,
        )

    @DrawableRes fun resolveDrawable(name: String?): Int? = name?.let { DRAWABLES[it] }

    private val ICONS: Map<String, ImageVector> =
        mapOf(
            "outlined.accessibility_new" to Icons.Outlined.AccessibilityNew,
            "outlined.admin_panel_settings" to Icons.Outlined.AdminPanelSettings,
            "outlined.android" to Icons.Outlined.Android,
            "outlined.aspect_ratio" to Icons.Outlined.AspectRatio,
            "outlined.block" to Icons.Outlined.Block,
            "outlined.content_copy" to Icons.Outlined.ContentCopy,
            "outlined.dark_mode" to Icons.Outlined.DarkMode,
            "outlined.extension" to Icons.Outlined.Widgets,
            "outlined.folder_open" to Icons.Outlined.FolderOpen,
            "outlined.folder_zip" to Icons.Outlined.FolderZip,
            "outlined.lock" to Icons.Outlined.Lock,
            "outlined.palette" to Icons.Outlined.Palette,
            "outlined.phone_android" to Icons.Outlined.PhoneAndroid,
            "outlined.power_settings_new" to Icons.Outlined.PowerSettingsNew,
            "outlined.receipt_long" to Icons.AutoMirrored.Outlined.ReceiptLong,
            "outlined.refresh" to Icons.Outlined.Refresh,
            "outlined.restart_alt" to Icons.Outlined.RestartAlt,
            "outlined.screen_lock_landscape" to Icons.Outlined.ScreenLockLandscape,
            "outlined.screen_lock_portrait" to Icons.Outlined.ScreenLockPortrait,
            "outlined.screen_rotation" to Icons.Outlined.ScreenRotation,
            "outlined.settings" to Icons.Outlined.Settings,
            "outlined.shield" to Icons.Outlined.Shield,
            "outlined.speed" to vendoredIcon(R.drawable.ic_mi_outlined_speed, "ic_mi_outlined_speed"),
            "outlined.terminal" to Icons.Outlined.Terminal,
            "outlined.tune" to Icons.Outlined.Tune,
            "outlined.visibility" to Icons.Outlined.Visibility,
            "outlined.visibility_off" to Icons.Outlined.VisibilityOff,
            "outlined.widgets" to Icons.Outlined.Widgets,
            "outlined.wifi" to Icons.Outlined.Wifi,
            "filled.add" to Icons.Filled.Add,
            "filled.check_circle" to Icons.Outlined.CheckCircle,
            "filled.delete" to Icons.Outlined.Delete,
            "filled.refresh" to Icons.Filled.Refresh,
        )

    fun resolve(name: String?): ImageVector = ICONS[name] ?: Icons.Outlined.Widgets
}
