package moe.shizuku.manager.ext.ui

import androidx.annotation.DrawableRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Coffee
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.ScreenLockLandscape
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.vendoredIcon
import androidx.compose.ui.graphics.vector.ImageVector
import moe.shizuku.manager.R

/** Closed lookup table mapping Lua icon and drawable names to kirizuku's vendored resources. */
object IconRegistry {
    private val DRAWABLES: Map<String, Int> =
        mapOf(
            "ic_tile_autostart" to R.drawable.ic_tile_autostart,
            "ic_tile_developer_options" to R.drawable.ic_tile_developer_options,
            "ic_tile_firewall" to R.drawable.ic_tile_firewall,
            "ic_tile_force_dark" to R.drawable.ic_tile_force_dark,
            "ic_tile_hiding" to R.drawable.ic_tile_hiding,
            "ic_tile_service" to R.drawable.ic_tile_service,
            "ic_tile_shell" to R.drawable.ic_tile_shell,
            "ic_tile_usb_debugging" to R.drawable.ic_tile_usb_debugging,
            "ic_tile_watchdog" to R.drawable.ic_tile_watchdog,
            "ic_tile_wireless_debugging" to R.drawable.ic_tile_wireless_debugging,
        )

    @DrawableRes fun resolveDrawable(name: String?): Int? = name?.let { DRAWABLES[it] }

    private val ICONS: Map<String, ImageVector> =
        mapOf(
            "outlined.ac_unit" to Icons.Outlined.AcUnit,
            "outlined.accessibility_new" to Icons.Outlined.AccessibilityNew,
            "outlined.admin_panel_settings" to Icons.Outlined.AdminPanelSettings,
            "outlined.android" to Icons.Outlined.Android,
            "outlined.aspect_ratio" to Icons.Outlined.AspectRatio,
            "outlined.battery_saver" to Icons.Outlined.BatterySaver,
            "outlined.block" to Icons.Outlined.Block,
            "outlined.bookmark_add" to Icons.Outlined.BookmarkAdd,
            "outlined.bookmark_border" to Icons.Outlined.BookmarkBorder,
            "outlined.code" to Icons.Outlined.Code,
            "outlined.coffee" to Icons.Outlined.Coffee,
            "outlined.content_copy" to Icons.Outlined.ContentCopy,
            "outlined.content_cut" to Icons.Outlined.ContentCut,
            "outlined.content_paste" to Icons.Outlined.ContentPaste,
            "outlined.create_new_folder" to Icons.Outlined.CreateNewFolder,
            "outlined.dark_mode" to Icons.Outlined.DarkMode,
            "outlined.delete_outline" to Icons.Outlined.DeleteOutline,
            "outlined.delete_sweep" to Icons.Outlined.DeleteSweep,
            "outlined.description" to Icons.Outlined.Description,
            "outlined.devices" to Icons.Outlined.Devices,
            "outlined.drive_file_rename_outline" to Icons.Outlined.DriveFileRenameOutline,
            "outlined.edit" to Icons.Outlined.Edit,
            "outlined.extension" to Icons.Outlined.Widgets,
            "outlined.folder" to Icons.Outlined.Folder,
            "outlined.folder_open" to Icons.Outlined.FolderOpen,
            "outlined.folder_zip" to Icons.Outlined.FolderZip,
            "outlined.history" to Icons.Outlined.History,
            "outlined.image" to Icons.Outlined.Image,
            "outlined.info" to Icons.Outlined.Info,
            "outlined.insert_drive_file" to Icons.Outlined.InsertDriveFile,
            "outlined.keyboard_arrow_down" to Icons.Outlined.KeyboardArrowDown,
            "outlined.keyboard_arrow_up" to Icons.Outlined.KeyboardArrowUp,
            "outlined.layers" to Icons.Outlined.Layers,
            "outlined.library_books" to Icons.Outlined.LibraryBooks,
            "outlined.lock" to Icons.Outlined.Lock,
            "outlined.movie" to Icons.Outlined.Movie,
            "outlined.music_note" to Icons.Outlined.MusicNote,
            "outlined.palette" to Icons.Outlined.Palette,
            "outlined.phone_android" to Icons.Outlined.PhoneAndroid,
            "outlined.play_arrow" to Icons.Outlined.PlayArrow,
            "outlined.power_settings_new" to Icons.Outlined.PowerSettingsNew,
            "outlined.receipt_long" to Icons.AutoMirrored.Outlined.ReceiptLong,
            "outlined.refresh" to Icons.Outlined.Refresh,
            "outlined.remove_circle_outline" to Icons.Outlined.RemoveCircleOutline,
            "outlined.restart_alt" to Icons.Outlined.RestartAlt,
            "outlined.save_alt" to Icons.Outlined.SaveAlt,
            "outlined.screen_lock_landscape" to Icons.Outlined.ScreenLockLandscape,
            "outlined.screen_lock_portrait" to Icons.Outlined.ScreenLockPortrait,
            "outlined.screen_rotation" to Icons.Outlined.ScreenRotation,
            "outlined.search" to Icons.Outlined.Search,
            "outlined.send" to Icons.AutoMirrored.Filled.Send,
            "outlined.settings" to Icons.Outlined.Settings,
            "outlined.share" to Icons.Outlined.Share,
            "outlined.shield" to Icons.Outlined.Shield,
            "outlined.sort" to Icons.Outlined.Sort,
            "outlined.speed" to vendoredIcon(R.drawable.ic_mi_outlined_speed, "ic_mi_outlined_speed"),
            "outlined.star" to Icons.Filled.Star,
            "outlined.star_border" to Icons.Outlined.StarBorder,
            "outlined.stop" to Icons.Outlined.Stop,
            "outlined.system_update" to Icons.Outlined.SystemUpdate,
            "outlined.terminal" to Icons.Outlined.Terminal,
            "outlined.text_fields" to Icons.Outlined.TextFields,
            "outlined.tune" to Icons.Outlined.Tune,
            "outlined.visibility" to Icons.Outlined.Visibility,
            "outlined.visibility_off" to Icons.Outlined.VisibilityOff,
            "outlined.widgets" to Icons.Outlined.Widgets,
            "outlined.wifi" to Icons.Outlined.Wifi,
            "outlined.wifi_tethering" to Icons.Outlined.WifiTethering,
            "outlined.work_outline" to
                vendoredIcon(R.drawable.ic_mi_outlined_work_outline, "ic_mi_outlined_work_outline"),
            "rounded.notifications" to Icons.Rounded.Notifications,
            "filled.add" to Icons.Filled.Add,
            "filled.arrow_back" to Icons.AutoMirrored.Filled.ArrowBack,
            "filled.check_circle" to Icons.Outlined.CheckCircle,
            "filled.close" to Icons.Filled.Close,
            "filled.delete" to Icons.Outlined.Delete,
            "filled.edit" to Icons.Outlined.Edit,
            "filled.open_in_new" to Icons.AutoMirrored.Filled.OpenInNew,
            "filled.folder" to Icons.Filled.Folder,
            "filled.refresh" to Icons.Filled.Refresh,
            "filled.star" to Icons.Filled.Star,
        )

    fun resolve(name: String?): ImageVector = ICONS[name] ?: Icons.Outlined.Widgets
}
