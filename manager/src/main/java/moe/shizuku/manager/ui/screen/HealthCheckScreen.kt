package moe.shizuku.manager.ui.screen

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.health.ExactAlarmState
import moe.shizuku.manager.health.HealthAction
import moe.shizuku.manager.health.HealthCheckId
import moe.shizuku.manager.health.HealthDetail
import moe.shizuku.manager.health.HealthEntry
import moe.shizuku.manager.health.HealthSnapshot
import moe.shizuku.manager.health.HealthStatus
import moe.shizuku.manager.health.LocalNetworkState
import moe.shizuku.manager.health.evaluateHealth
import moe.shizuku.manager.start.hasPermission
import moe.shizuku.manager.start.hasWriteSecureSettings
import moe.shizuku.manager.start.isPermissionPermanentlyDenied
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.openAppSettings
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.compatibility.DeviceCompatibility

private fun readHealthSnapshot(context: Context): HealthSnapshot {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    val exactAlarms =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            ExactAlarmState.NotRequired
        } else if (context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true) {
            ExactAlarmState.Allowed
        } else {
            ExactAlarmState.Missing
        }
    val localPermission = localNetworkPermission()
    val localNetwork =
        when {
            localPermission == null -> LocalNetworkState.NotRequired
            context.hasPermission(localPermission) -> LocalNetworkState.Granted
            else -> LocalNetworkState.Missing(localPermission)
        }
    return HealthSnapshot(
        running = ShizukuStateMachine.isRunning(),
        method = ShizukuSettings.getStartMethod(),
        developerOptions = EnvironmentUtils.developerOptionsState(),
        developerOptionsIntentionallyOff = ShizukuSettings.getAdbWithoutDeveloperOptions(),
        usbDebugging = EnvironmentUtils.usbDebuggingState(),
        wirelessDebugging = EnvironmentUtils.wirelessDebuggingState(),
        writeSecureSettings = context.hasWriteSecureSettings(),
        batteryUnrestricted = SettingsHelper.isIgnoringBatteryOptimizations(context),
        backgroundRestricted =
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true,
        notificationsAllowed =
            context.notificationsAllowed() && notificationManager?.areNotificationsEnabled() != false,
        exactAlarms = exactAlarms,
        localNetwork = localNetwork,
        miui = runCatching { DeviceCompatibility.isMiui() }.getOrDefault(false),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthCheckScreen(onBack: () -> Unit, onOpenPermissions: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var stuckPermissions by remember { mutableStateOf(emptySet<String>()) }
    var askedPermission by remember { mutableStateOf<String?>(null) }

    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val asked = askedPermission
            askedPermission = null
            if (!granted && asked != null && context.isPermissionPermanentlyDenied(asked)) {
                stuckPermissions = stuckPermissions + asked
                context.openAppSettings()
            }
            refresh++
        }

    fun askFor(permission: String) {
        if (permission in stuckPermissions) {
            context.openAppSettings()
        } else {
            askedPermission = permission
            permissionLauncher.launch(permission)
        }
    }

    fun dispatch(action: HealthAction) {
        when (action) {
            HealthAction.OpenDeveloperOptions -> SettingsPage.Developer.HighlightWirelessDebugging.launch(context)
            HealthAction.OpenWirelessDebugging -> SettingsHelper.launchOrHighlightWirelessDebugging(context)
            HealthAction.OpenPermissions -> onOpenPermissions()
            HealthAction.FixBattery ->
                SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context) { refresh++ }
            HealthAction.OpenAppInfo -> context.openAppSettings()
            HealthAction.OpenNotifications ->
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !context.hasPermission(NOTIFICATIONS_PERMISSION)
                ) {
                    askFor(NOTIFICATIONS_PERMISSION)
                } else {
                    SettingsPage.Notifications.NotificationSettings.launch(context)
                }
            HealthAction.OpenExactAlarms -> openExactAlarmSettings(context)
            is HealthAction.RequestPermission -> askFor(action.permission)
        }
    }

    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = { refresh++ }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ShizukuStateMachine.update()
        refresh++
    }

    val entries = remember(refresh) { evaluateHealth(readHealthSnapshot(context)) }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.settings_health_check), onBack)

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                item { HealthSummary(entries = entries, onRefresh = { refresh++ }) }
                items(entries, key = { it.id }) { entry ->
                    HealthRow(entry = entry, onAction = ::dispatch)
                }
            }

            ScrollToTopButton(
                listState = listState,
                bottomPadding = 16.dp,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

@Composable
private fun HealthSummary(entries: List<HealthEntry>, onRefresh: () -> Unit) {
    SegmentedCard {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.MonitorHeart,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text =
                        stringResource(
                            R.string.health_check_summary_counts,
                            entries.count { it.status == HealthStatus.OK },
                            entries.count { it.status == HealthStatus.NEEDS_ATTENTION },
                            entries.count { it.status == HealthStatus.UNKNOWN },
                        ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = stringResource(R.string.health_check_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PillButtonQuiet(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.health_check_refresh))
            }
        }
    }
}

@Composable
private fun HealthRow(entry: HealthEntry, onAction: (HealthAction) -> Unit) {
    SegmentedCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier =
                        Modifier.size(40.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconFor(entry.id),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = stringResource(titleFor(entry.id)),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                HealthStatusPill(entry.status)
            }
            Text(
                text = stringResource(detailFor(entry.detail)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            entry.action?.let { action ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PillButton(onClick = { onAction(action) }) { Text(stringResource(actionLabelFor(action))) }
                }
            }
        }
    }
}

@Composable
private fun HealthStatusPill(status: HealthStatus) {
    val (label, container, content) =
        when (status) {
            HealthStatus.OK ->
                Triple(
                    R.string.health_check_status_ok,
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                )
            HealthStatus.NEEDS_ATTENTION ->
                Triple(
                    R.string.health_check_status_needs_attention,
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                )
            HealthStatus.UNKNOWN ->
                Triple(
                    R.string.health_check_status_unknown,
                    MaterialTheme.colorScheme.surfaceContainerHighest,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector =
                    if (status == HealthStatus.OK) Icons.Outlined.CheckCircle else Icons.Outlined.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(text = stringResource(label), style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun iconFor(id: HealthCheckId): ImageVector =
    when (id) {
        HealthCheckId.SERVICE -> Icons.Outlined.PowerSettingsNew
        HealthCheckId.DEVELOPER_OPTIONS -> Icons.Outlined.DeveloperMode
        HealthCheckId.WIRELESS_DEBUGGING -> Icons.Outlined.Wifi
        HealthCheckId.USB_DEBUGGING -> Icons.Outlined.Usb
        HealthCheckId.WRITE_SECURE_SETTINGS -> Icons.Outlined.AdminPanelSettings
        HealthCheckId.BATTERY_OPTIMIZATION -> Icons.Rounded.BatterySaver
        HealthCheckId.BACKGROUND_RESTRICTION -> Icons.Outlined.Visibility
        HealthCheckId.AUTOSTART -> Icons.Outlined.RocketLaunch
        HealthCheckId.MIUI_MOBILE_DATA -> Icons.Outlined.WifiTethering
        HealthCheckId.NOTIFICATIONS -> Icons.Rounded.Notifications
        HealthCheckId.EXACT_ALARMS -> Icons.Outlined.History
        HealthCheckId.LOCAL_NETWORK -> Icons.Outlined.Wifi
    }

@StringRes
private fun titleFor(id: HealthCheckId): Int =
    when (id) {
        HealthCheckId.SERVICE -> R.string.service
        HealthCheckId.DEVELOPER_OPTIONS -> R.string.developer_options
        HealthCheckId.WIRELESS_DEBUGGING -> R.string.wireless_debugging
        HealthCheckId.USB_DEBUGGING -> R.string.usb_debugging
        HealthCheckId.WRITE_SECURE_SETTINGS -> R.string.diagnostics_write_secure
        HealthCheckId.BATTERY_OPTIMIZATION -> R.string.battery_optimization
        HealthCheckId.BACKGROUND_RESTRICTION -> R.string.health_check_background_title
        HealthCheckId.AUTOSTART -> R.string.health_check_autostart_title
        HealthCheckId.MIUI_MOBILE_DATA -> R.string.health_check_mobile_data_title
        HealthCheckId.NOTIFICATIONS -> R.string.permissions_notifications
        HealthCheckId.EXACT_ALARMS -> R.string.health_check_exact_alarm_title
        HealthCheckId.LOCAL_NETWORK -> R.string.diagnostics_local_network
    }

@StringRes
private fun detailFor(detail: HealthDetail): Int =
    when (detail) {
        HealthDetail.SERVICE_RUNNING -> R.string.health_check_service_running
        HealthDetail.SERVICE_STOPPED -> R.string.health_check_service_stopped
        HealthDetail.DEVELOPER_ON -> R.string.health_check_developer_on
        HealthDetail.DEVELOPER_OFF -> R.string.health_check_developer_off
        HealthDetail.DEVELOPER_INTENTIONALLY_OFF -> R.string.health_check_developer_intentionally_off
        HealthDetail.SWITCH_UNKNOWN -> R.string.health_check_switch_unknown
        HealthDetail.WIRELESS_ON -> R.string.health_check_wireless_on
        HealthDetail.WIRELESS_OFF_REQUIRED -> R.string.health_check_wireless_off_required
        HealthDetail.WIRELESS_OFF_NOT_REQUIRED -> R.string.health_check_wireless_off_not_required
        HealthDetail.USB_ON -> R.string.health_check_usb_on
        HealthDetail.USB_OFF_REQUIRED -> R.string.health_check_usb_off_required
        HealthDetail.USB_OFF_NOT_REQUIRED -> R.string.health_check_usb_off_not_required
        HealthDetail.WRITE_SECURE_GRANTED -> R.string.health_check_write_secure_granted
        HealthDetail.WRITE_SECURE_MISSING -> R.string.health_check_write_secure_missing
        HealthDetail.BATTERY_UNRESTRICTED -> R.string.health_check_battery_unrestricted
        HealthDetail.BATTERY_OPTIMIZED -> R.string.health_check_battery_optimized
        HealthDetail.BACKGROUND_UNRESTRICTED -> R.string.health_check_background_unrestricted
        HealthDetail.BACKGROUND_RESTRICTED -> R.string.health_check_background_restricted
        HealthDetail.AUTOSTART_MANUAL -> R.string.health_check_autostart_summary
        HealthDetail.MIUI_MOBILE_DATA_MANUAL -> R.string.health_check_mobile_data_summary
        HealthDetail.NOTIFICATIONS_ALLOWED -> R.string.health_check_notifications_allowed
        HealthDetail.NOTIFICATIONS_BLOCKED -> R.string.health_check_notifications_blocked
        HealthDetail.EXACT_ALARM_ALLOWED -> R.string.health_check_exact_alarm_allowed
        HealthDetail.EXACT_ALARM_MISSING -> R.string.health_check_exact_alarm_missing
        HealthDetail.EXACT_ALARM_NOT_REQUIRED -> R.string.health_check_exact_alarm_not_required
        HealthDetail.LOCAL_NETWORK_GRANTED -> R.string.health_check_permission_granted
        HealthDetail.LOCAL_NETWORK_MISSING -> R.string.health_check_permission_missing
    }

@StringRes
private fun actionLabelFor(action: HealthAction): Int =
    when (action) {
        HealthAction.OpenDeveloperOptions,
        HealthAction.OpenWirelessDebugging -> R.string.health_check_open_developer_options
        HealthAction.OpenPermissions -> R.string.health_check_open_permissions
        HealthAction.FixBattery -> R.string.snackbar_action_fix
        HealthAction.OpenAppInfo -> R.string.app_info
        HealthAction.OpenNotifications,
        HealthAction.OpenExactAlarms -> R.string.settings
        is HealthAction.RequestPermission -> R.string.allow
    }

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val _ =
        runCatching {
            context.startActivity(
                Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.fromParts("package", context.packageName, null),
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
}
