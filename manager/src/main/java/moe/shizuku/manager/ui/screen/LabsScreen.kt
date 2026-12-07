package moe.shizuku.manager.ui.screen

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.FirewallChain
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.ForceDark
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.RingerLock
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.ui.Detail
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.televisionReturnFocus

private val ActiveDotSize = 10.dp

/** Not a theme role: the palette follows the wallpaper, and this dot must mean the same on every device. */
private val ActiveGreen = Color(0xFF34C759)

/** The screens that are gone to rather than lived in, as one list instead of a tab each. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabsScreen(bottomPadding: Dp, active: Boolean = true, onOpenDetail: (Detail) -> Unit) {
    val context = LocalContext.current

    // Re-read on every return to the tab, which is when a change made in a list is about to be looked at.
    var refresh by remember { mutableIntStateOf(0) }
    var activeDetails by remember { mutableStateOf<Set<Detail>>(emptySet()) }
    // Android 13 has chain 3; on 11 and 12 some ROMs expose it and some do not, so the device is asked.
    var firewallAvailable by remember {
        mutableStateOf(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (active) refresh++
    }
    LaunchedEffect(active, refresh) {
        if (!active) return@LaunchedEffect
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            firewallAvailable = withContext(Dispatchers.IO) { FirewallChain.isAvailable() }
        }
        activeDetails = withContext(Dispatchers.IO) { activeFeatures(context) }
    }
    val entries =
        listOfNotNull(
            LabEntry(R.string.app_ops, Icons.Outlined.AdminPanelSettings, Detail.APP_OPS),
            LabEntry(R.string.shell, Icons.Outlined.Terminal, Detail.SHELL),
            LabEntry(AppToggleFeature.FIREWALL.titleRes, AppToggleFeature.FIREWALL.icon, Detail.FIREWALL).takeIf {
                firewallAvailable
            },
            LabEntry(
                AppToggleFeature.AUTOSTART.titleRes,
                AppToggleFeature.AUTOSTART.icon,
                Detail.AUTOSTART,
            ),
            LabEntry(R.string.hiding, Icons.Outlined.VisibilityOff, Detail.HIDING),
            LabEntry(R.string.tab_log, Icons.AutoMirrored.Outlined.ReceiptLong, Detail.LOG),
            LabEntry(R.string.tab_device_info, Icons.Outlined.PhoneAndroid, Detail.DEVICE_INFO),
            LabEntry(R.string.tab_force_dark, Icons.Outlined.DarkMode, Detail.FORCE_DARK),
            // `cmd audio set-ringer-mode` arrived with Android 15.
            LabEntry(R.string.sound_lock, Icons.Outlined.Lock, Detail.RINGER_LOCK).takeIf { RingerLock.isSupported() },
            LabEntry(R.string.tab_accessibility, Icons.Outlined.AccessibilityNew, Detail.ACCESSIBILITY),
            LabEntry(R.string.tab_activities, Icons.Outlined.Widgets, Detail.ACTIVITIES),
            LabEntry(R.string.labs_quick_tiles, Icons.Outlined.Tune, Detail.QUICK_TILES),
            LabEntry(R.string.tab_power, Icons.Outlined.PowerSettingsNew, Detail.POWER),
            LabEntry(R.string.tab_display, Icons.Outlined.AspectRatio, Detail.DISPLAY),
            LabEntry(R.string.rotation, Icons.Outlined.ScreenRotation, Detail.ROTATION).takeIf {
                RotationOverride.isSupported()
            },
            LabEntry(R.string.tab_wifi_passwords, Icons.Outlined.Wifi, Detail.WIFI_PASSWORDS),
            LabEntry(R.string.tab_files, Icons.Outlined.FolderOpen, Detail.FILES),
            LabEntry(R.string.tab_install, Icons.Outlined.Android, Detail.INSTALL),
            LabEntry(R.string.more_apps, Icons.Outlined.Extension, Detail.MORE_APPS),
        )

    // By translated name, so a new row lands where its name goes.
    val rows =
        entries.map { entry -> entry to stringResource(entry.labelRes) }.sortedBy { (_, label) -> label.lowercase() }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.tab_labs)) },
            windowInsets = watchTopAppBarInsets(),
        )

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
            spacing = 13.dp,
        ) {
            items(rows, key = { (entry, _) -> entry.detail.name }) { (entry, label) ->
                SegmentedCard {
                    SegmentedListItem(
                        modifier = Modifier.televisionReturnFocus(entry.detail),
                        centerSlots = true,
                        leadingContent = {
                            Box {
                                FeaturePlateIcon(entry.icon)

                                if (entry.detail in activeDetails) {
                                    Box(
                                        modifier =
                                            Modifier.align(Alignment.BottomEnd)
                                                .offset(x = 2.dp, y = 2.dp)
                                                .size(ActiveDotSize)
                                                .background(ActiveGreen, CircleShape)
                                    )
                                }
                            }
                        },
                        headlineContent = { Text(label) },
                        trailingContent = {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                            )
                        },
                        onClick = { onOpenDetail(entry.detail) },
                    )
                }
            }
        }
    }
}

/**
 * The features doing something now: switched on *and* with apps to act on, since either alone is a setting, not a
 * state. Autostart asks the platform, so this runs off the main thread. Browsers like app ops have no state to report.
 */
private fun activeFeatures(context: Context): Set<Detail> = buildSet {
    AppToggleFeature.entries.forEach { feature ->
        // All six hiding modes light the one Hiding row.
        val detail =
            if (feature.signal != null) {
                Detail.HIDING
            } else {
                Detail.of(feature) ?: return@forEach
            }

        val count =
            when {
                feature.signal != null ->
                    if (HidingLists.isSignalEnabled(feature.signal)) HidingLists.appsFor(feature.signal).size else 0

                feature == AppToggleFeature.AUTOSTART -> AppOps.readOpDeniedInstalled(feature.op).size
                else -> FirewallList.readFirewallBlockedInstalled().size
            }

        if (count > 0) add(detail)
    }

    if (ForceDark.hasWorkToDo()) add(Detail.FORCE_DARK)

    if (RingerLock.hasWorkToDo()) add(Detail.RINGER_LOCK)

    if (RotationOverride.isSupported() && RotationOverride.hasWorkToDo()) {
        add(Detail.ROTATION)
    }

    if (AccessibilityKeepAlive.isEnabled(context) && AccessibilityKeepAlive.pinned(context).isNotEmpty()) {
        add(Detail.ACCESSIBILITY)
    }
}

private data class LabEntry(
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
    val detail: Detail,
)
