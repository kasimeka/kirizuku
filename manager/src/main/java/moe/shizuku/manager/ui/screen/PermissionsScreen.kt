package moe.shizuku.manager.ui.screen

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.home.isAccessibilityEnabled
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.start.PhantomProcessKiller
import moe.shizuku.manager.start.hasPermission
import moe.shizuku.manager.start.isPermissionPermanentlyDenied
import moe.shizuku.manager.start.localHotspotPermission
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.openAppSettings
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import rikka.core.util.ClipboardUtils

// Inlined; only asked for where [notificationsAllowed] says the release has it, which lint cannot follow.
@SuppressLint("InlinedApi") internal const val NOTIFICATIONS_PERMISSION = android.Manifest.permission.POST_NOTIFICATIONS

internal fun Context.notificationsAllowed(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasPermission(NOTIFICATIONS_PERMISSION)

/**
 * Everything the app needs permission for, across runtime permissions, adb-only grants and the battery whitelist, in
 * one place rather than asked for wherever it happened to be needed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current

    // Android 16 reports the hotspot through the nearby-devices row; 13 to 15 lack local-network; 17 splits the two.
    val hotspotPermission = localHotspotPermission()?.takeIf { it != localNetworkPermission() }
    var grants by remember { mutableStateOf(readGrants(context, hotspotPermission)) }

    fun refresh() {
        grants = readGrants(context, hotspotPermission)
    }

    var askedPermission by remember { mutableStateOf<String?>(null) }
    var stuckPermissions by remember { mutableStateOf(emptySet<String>()) }
    val scope = rememberCoroutineScope()

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val asked = askedPermission
            askedPermission = null
            // No rationale left means the dialog will never show again, so the row offers settings instead.
            if (!granted && asked != null && context.isPermissionPermanentlyDenied(asked)) {
                stuckPermissions = stuckPermissions + asked
                Toast.makeText(context, resources.getString(R.string.permissions_open_settings_hint), Toast.LENGTH_LONG)
                    .show()
                context.openAppSettings()
            }
            refresh()
        }

    fun askFor(permission: String, action: () -> Unit) {
        if (permission in stuckPermissions) {
            context.openAppSettings()
        } else {
            askedPermission = permission
            action()
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val writeSecureSettingsCommand =
        "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.settings_permissions), onBack)

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                item {
                    RuntimePermissionRow(
                        icon = Icons.Rounded.Notifications,
                        headline = R.string.permissions_notifications,
                        reason = R.string.permissions_notifications_summary,
                        granted = grants.notifications,
                        stuck = NOTIFICATIONS_PERMISSION in stuckPermissions,
                        onAction = {
                            askFor(NOTIFICATIONS_PERMISSION) { permissionLauncher.launch(NOTIFICATIONS_PERMISSION) }
                        },
                    )
                }

                val discoveryPermission = localNetworkPermission()
                if (discoveryPermission != null) {
                    item {
                        RuntimePermissionRow(
                            icon = Icons.Rounded.Wifi,
                            headline = R.string.permissions_nearby,
                            reason = R.string.permissions_nearby_summary,
                            granted = grants.localNetwork,
                            stuck = discoveryPermission in stuckPermissions,
                            onAction = {
                                askFor(discoveryPermission) { permissionLauncher.launch(discoveryPermission) }
                            },
                        )
                    }
                }

                val permission = hotspotPermission
                if (permission != null) {
                    item {
                        RuntimePermissionRow(
                            icon = Icons.Rounded.Wifi,
                            headline = R.string.permissions_hotspot,
                            reason = R.string.permissions_hotspot_summary,
                            granted = grants.hotspot,
                            stuck = permission in stuckPermissions,
                            onAction = {
                                askFor(permission) { permissionLauncher.launch(permission) }
                            },
                        )
                    }
                }

                item {
                    PermissionRow(
                        icon = Icons.Rounded.AdminPanelSettings,
                        headline = stringResource(R.string.permissions_write_secure_settings),
                        reason = stringResource(R.string.permissions_write_secure_settings_summary),
                        granted = grants.writeSecureSettings,
                        // adb-only: the action copies the command.
                        actionLabel = stringResource(R.string.copy),
                        onAction = { copyCommand(context, writeSecureSettingsCommand) },
                    )
                }

                // Shell commands rather than dialogs; without a server, usage access falls back to Android's page and
                // exit reasons to
                // the copied command.
                item {
                    PermissionRow(
                        icon = Icons.Rounded.Lock,
                        headline = stringResource(R.string.permissions_usage_access),
                        reason = stringResource(R.string.permissions_usage_access_summary),
                        granted = grants.usageAccess,
                        actionLabel = stringResource(R.string.allow),
                        onAction = {
                            scope.launch {
                                withContext(Dispatchers.IO) { HidingGrants.ensure() }
                                refresh()
                                if (!HidingGrants.usageAccess()) {
                                    SettingsPage.UsageAccess.launch(context)
                                }
                            }
                        },
                    )
                }

                item {
                    PermissionRow(
                        icon = Icons.Rounded.Info,
                        headline = stringResource(R.string.permissions_dump),
                        reason = stringResource(R.string.permissions_dump_summary),
                        granted = grants.dump,
                        actionLabel = stringResource(R.string.allow),
                        onAction = {
                            scope.launch {
                                withContext(Dispatchers.IO) { HidingGrants.ensure() }
                                grants = grants.copy(dump = HidingGrants.dump())
                                if (!HidingGrants.dump()) {
                                    copyCommand(
                                        context,
                                        "adb shell pm grant ${context.packageName} android.permission.DUMP",
                                    )
                                }
                            }
                        },
                    )
                }

                item {
                    PermissionRow(
                        icon = Icons.Rounded.Visibility,
                        headline = stringResource(R.string.permissions_accessibility),
                        reason = stringResource(R.string.permissions_accessibility_summary),
                        granted = grants.accessibility,
                        actionLabel = stringResource(R.string.enable),
                        onAction = { SettingsPage.Accessibility.launch(context) },
                    )
                }

                item {
                    PermissionRow(
                        icon = Icons.Rounded.BatterySaver,
                        headline = stringResource(R.string.battery_optimization),
                        reason = stringResource(R.string.permissions_battery_summary),
                        granted = grants.batteryIgnored,
                        actionLabel = stringResource(R.string.snackbar_action_fix),
                        onAction = {
                            SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context) {
                                refresh()
                            }
                        },
                    )
                }

                item { PhantomRow(granted = grants.processesSurvive, refresh = ::refresh) }
            }

            ScrollToTopButton(
                listState = listState,
                bottomPadding = 16.dp,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

private data class Grants(
    val notifications: Boolean,
    val writeSecureSettings: Boolean,
    val batteryIgnored: Boolean,
    val accessibility: Boolean,
    val localNetwork: Boolean,
    val hotspot: Boolean,
    val usageAccess: Boolean,
    val dump: Boolean,
    val processesSurvive: Boolean,
)

private fun Context.hasOptionalPermission(permission: String?): Boolean =
    permission == null || hasPermission(permission)

private fun readGrants(context: Context, hotspotPermission: String?): Grants =
    Grants(
        notifications = context.notificationsAllowed(),
        writeSecureSettings = context.hasPermission(WRITE_SECURE_SETTINGS),
        batteryIgnored = SettingsHelper.isIgnoringBatteryOptimizations(context),
        accessibility = context.isAccessibilityEnabled(),
        localNetwork = context.hasOptionalPermission(localNetworkPermission()),
        hotspot = context.hasOptionalPermission(hotspotPermission),
        usageAccess = HidingGrants.usageAccess(),
        dump = HidingGrants.dump(),
        processesSurvive = PhantomProcessKiller.isMonitorDisabled(context),
    )

@Composable
private fun RuntimePermissionRow(
    icon: ImageVector,
    @StringRes headline: Int,
    @StringRes reason: Int,
    granted: Boolean,
    stuck: Boolean,
    onAction: () -> Unit,
) {
    PermissionRow(
        icon = icon,
        headline = stringResource(headline),
        reason = stringResource(reason),
        granted = granted,
        actionLabel = stringResource(if (stuck) R.string.settings else R.string.allow),
        onAction = onAction,
    )
}

/** The only row that changes the device (see [PhantomProcessKiller]), so it offers the way back too. */
@Composable
private fun PhantomRow(granted: Boolean, refresh: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    fun change(change: (Context) -> Boolean) {
        scope.launch {
            val changed = withContext(Dispatchers.IO) { change(context) }
            refresh()
            if (!changed) {
                Toast.makeText(context, resources.getString(R.string.permissions_phantom_failed), Toast.LENGTH_LONG)
                    .show()
            }
        }
    }
    PermissionRow(
        icon = Icons.Rounded.Memory,
        headline = stringResource(R.string.permissions_phantom),
        reason = stringResource(R.string.permissions_phantom_summary),
        granted = granted,
        actionLabel = stringResource(R.string.allow),
        onAction = { change(PhantomProcessKiller::disable) },
        revertLabel = stringResource(R.string.deny),
        onRevert = { change(PhantomProcessKiller::restore) },
    )
}

private fun copyCommand(context: Context, command: String) {
    if (ClipboardUtils.put(context, command)) {
        Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
    }
}

/** Laid out by hand: a list item puts trailing content level with the headline of a tall row. */
@Composable
internal fun PermissionRow(
    icon: ImageVector,
    headline: String,
    reason: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    // Only for a grant that is a device change; a given permission cannot be taken back here.
    revertLabel: String? = null,
    onRevert: (() -> Unit)? = null,
) {
    SegmentedCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier.size(40.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.bodyLarge)
                Text(
                    reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = stringResource(R.string.allowed),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    if (revertLabel != null && onRevert != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        PillButtonQuiet(onClick = onRevert) { Text(revertLabel) }
                    }
                }
            } else {
                PillButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}
