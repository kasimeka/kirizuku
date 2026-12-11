package moe.shizuku.manager.ui.screen

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.widget.Toast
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
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RocketLaunch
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.health.ExactAlarmState
import moe.shizuku.manager.health.HealthAction
import moe.shizuku.manager.health.HealthCheckId
import moe.shizuku.manager.health.HealthDetail
import moe.shizuku.manager.health.HealthEntry
import moe.shizuku.manager.health.HealthSnapshot
import moe.shizuku.manager.health.HealthStatus
import moe.shizuku.manager.health.OptionalPermissionState
import moe.shizuku.manager.health.evaluateHealth
import moe.shizuku.manager.home.isAccessibilityEnabled
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.start.NOTIFICATIONS_PERMISSION
import moe.shizuku.manager.start.hasPermission
import moe.shizuku.manager.start.hasWriteSecureSettings
import moe.shizuku.manager.start.localHotspotPermission
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.notificationsAllowed
import moe.shizuku.manager.start.openAppSettings
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.rememberPermissionRequester
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.compatibility.DeviceCompatibility
import rikka.core.util.ClipboardUtils

private fun readOptionalPermission(context: Context, permission: String?): OptionalPermissionState =
    when {
        permission == null -> OptionalPermissionState.NotRequired
        context.hasPermission(permission) -> OptionalPermissionState.Granted
        else -> OptionalPermissionState.Missing
    }

private fun readHealthSnapshot(context: Context): HealthSnapshot {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    val exactAlarms =
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> ExactAlarmState.NotRequired
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true ->
                ExactAlarmState.Allowed
            else -> ExactAlarmState.Missing
        }
    val localPermission = localNetworkPermission()
    // Android 16 reports hotspot through the nearby-devices row; 13 to 15 lack local-network; 17 splits the two.
    val hotspotPermission = localHotspotPermission()?.takeIf { it != localPermission }
    return HealthSnapshot(
        notificationsAllowed =
            context.notificationsAllowed() && notificationManager?.areNotificationsEnabled() != false,
        localNetwork = readOptionalPermission(context, localPermission),
        hotspot = readOptionalPermission(context, hotspotPermission),
        writeSecureSettings = context.hasWriteSecureSettings(),
        batteryUnrestricted = SettingsHelper.isIgnoringBatteryOptimizations(context),
        backgroundRestricted =
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true,
        exactAlarms = exactAlarms,
        usageAccess = HidingGrants.usageAccess(),
        dump = HidingGrants.dump(),
        accessibility = context.isAccessibilityEnabled(),
        miui = runCatching { DeviceCompatibility.isMiui() }.getOrDefault(false),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthCheckScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val requester = rememberPermissionRequester(onResult = { refresh++ })

    fun copyCommand(command: String) {
        if (ClipboardUtils.put(context, command)) {
            Toast.makeText(context, context.getString(R.string.toast_copied_to_clipboard), Toast.LENGTH_SHORT).show()
        }
    }

    fun dispatch(action: HealthAction) {
        when (action) {
            HealthAction.OpenNotifications ->
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !context.hasPermission(NOTIFICATIONS_PERMISSION)
                ) {
                    requester.request(NOTIFICATIONS_PERMISSION)
                } else {
                    SettingsPage.Notifications.NotificationSettings.launch(context)
                }
            HealthAction.RequestLocalNetwork -> localNetworkPermission()?.let(requester.request)
            HealthAction.RequestHotspot ->
                localHotspotPermission()?.takeIf { it != localNetworkPermission() }?.let(requester.request)
            HealthAction.CopyWriteSecureCommand ->
                copyCommand("adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
            HealthAction.FixBattery ->
                SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context) { refresh++ }
            HealthAction.OpenAppInfo -> context.openAppSettings()
            HealthAction.OpenExactAlarms -> SettingsPage.ExactAlarms.launch(context)
            HealthAction.GrantUsageAccess ->
                scope.launch {
                    withContext(Dispatchers.IO) { HidingGrants.ensure() }
                    refresh++
                    if (!HidingGrants.usageAccess()) SettingsPage.UsageAccess.launch(context)
                }
            HealthAction.GrantDump ->
                scope.launch {
                    withContext(Dispatchers.IO) { HidingGrants.ensure() }
                    refresh++
                    if (!HidingGrants.dump()) {
                        copyCommand("adb shell pm grant ${context.packageName} android.permission.DUMP")
                    }
                }
            HealthAction.OpenAccessibility -> SettingsPage.Accessibility.launch(context)
        }
    }

    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = { refresh++ }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    var entries by remember { mutableStateOf<List<HealthEntry>>(emptyList()) }
    LaunchedEffect(refresh) {
        entries =
            withContext(Dispatchers.IO) {
                ShizukuStateMachine.update()
                evaluateHealth(readHealthSnapshot(context))
            }
    }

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
            HealthStatus.OPTIONAL ->
                Triple(
                    R.string.health_check_status_optional,
                    MaterialTheme.colorScheme.surfaceContainerHighest,
                    MaterialTheme.colorScheme.onSurfaceVariant,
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
        HealthCheckId.NOTIFICATIONS -> Icons.Rounded.Notifications
        HealthCheckId.LOCAL_NETWORK,
        HealthCheckId.HOTSPOT -> Icons.Outlined.Wifi
        HealthCheckId.WRITE_SECURE_SETTINGS -> Icons.Outlined.AdminPanelSettings
        HealthCheckId.BATTERY_OPTIMIZATION -> Icons.Rounded.BatterySaver
        HealthCheckId.BACKGROUND_RESTRICTION,
        HealthCheckId.ACCESSIBILITY -> Icons.Outlined.Visibility
        HealthCheckId.EXACT_ALARMS -> Icons.Outlined.History
        HealthCheckId.USAGE_ACCESS -> Icons.Outlined.Lock
        HealthCheckId.DUMP -> Icons.Outlined.Info
        HealthCheckId.AUTOSTART -> Icons.Outlined.RocketLaunch
        HealthCheckId.MIUI_MOBILE_DATA -> Icons.Outlined.WifiTethering
    }

@StringRes
private fun titleFor(id: HealthCheckId): Int =
    when (id) {
        HealthCheckId.NOTIFICATIONS -> R.string.permissions_notifications
        HealthCheckId.LOCAL_NETWORK -> R.string.permissions_nearby
        HealthCheckId.HOTSPOT -> R.string.permissions_hotspot
        HealthCheckId.WRITE_SECURE_SETTINGS -> R.string.permissions_write_secure_settings
        HealthCheckId.BATTERY_OPTIMIZATION -> R.string.battery_optimization
        HealthCheckId.BACKGROUND_RESTRICTION -> R.string.health_check_background_title
        HealthCheckId.EXACT_ALARMS -> R.string.health_check_exact_alarm_title
        HealthCheckId.USAGE_ACCESS -> R.string.permissions_usage_access
        HealthCheckId.DUMP -> R.string.permissions_dump
        HealthCheckId.ACCESSIBILITY -> R.string.permissions_accessibility
        HealthCheckId.AUTOSTART -> R.string.health_check_autostart_title
        HealthCheckId.MIUI_MOBILE_DATA -> R.string.health_check_mobile_data_title
    }

@StringRes
private fun detailFor(detail: HealthDetail): Int =
    when (detail) {
        HealthDetail.NOTIFICATIONS_ALLOWED -> R.string.health_check_notifications_allowed
        HealthDetail.NOTIFICATIONS_BLOCKED -> R.string.health_check_notifications_blocked
        HealthDetail.LOCAL_NETWORK_GRANTED -> R.string.health_check_permission_granted
        HealthDetail.LOCAL_NETWORK_MISSING -> R.string.health_check_permission_missing
        HealthDetail.HOTSPOT_SUMMARY -> R.string.permissions_hotspot_summary
        HealthDetail.WRITE_SECURE_GRANTED -> R.string.health_check_write_secure_granted
        HealthDetail.WRITE_SECURE_MISSING -> R.string.health_check_write_secure_missing
        HealthDetail.BATTERY_UNRESTRICTED -> R.string.health_check_battery_unrestricted
        HealthDetail.BATTERY_OPTIMIZED -> R.string.health_check_battery_optimized
        HealthDetail.BACKGROUND_UNRESTRICTED -> R.string.health_check_background_unrestricted
        HealthDetail.BACKGROUND_RESTRICTED -> R.string.health_check_background_restricted
        HealthDetail.EXACT_ALARM_ALLOWED -> R.string.health_check_exact_alarm_allowed
        HealthDetail.EXACT_ALARM_MISSING -> R.string.health_check_exact_alarm_missing
        HealthDetail.EXACT_ALARM_NOT_REQUIRED -> R.string.health_check_exact_alarm_not_required
        HealthDetail.USAGE_ACCESS_SUMMARY -> R.string.permissions_usage_access_summary
        HealthDetail.DUMP_SUMMARY -> R.string.permissions_dump_summary
        HealthDetail.ACCESSIBILITY_SUMMARY -> R.string.permissions_accessibility_summary
        HealthDetail.AUTOSTART_MANUAL -> R.string.health_check_autostart_summary
        HealthDetail.MIUI_MOBILE_DATA_MANUAL -> R.string.health_check_mobile_data_summary
    }

@StringRes
private fun actionLabelFor(action: HealthAction): Int =
    when (action) {
        HealthAction.OpenNotifications,
        HealthAction.OpenExactAlarms -> R.string.settings
        HealthAction.RequestLocalNetwork,
        HealthAction.RequestHotspot,
        HealthAction.GrantUsageAccess,
        HealthAction.GrantDump -> R.string.allow
        HealthAction.CopyWriteSecureCommand -> R.string.copy
        HealthAction.FixBattery -> R.string.snackbar_action_fix
        HealthAction.OpenAppInfo -> R.string.app_info
        HealthAction.OpenAccessibility -> R.string.enable
    }
