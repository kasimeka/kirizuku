package moe.shizuku.manager.ui.screen

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.Grace
import moe.shizuku.manager.manage.GraceMinutes
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingGraceSettings
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.ui.Detail
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.SectionHeader
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.televisionReturnFocus

/** No hidden/shown state: that changes with the foreground app and would be stale within the second. */
private data class ModeRow(
    val signal: Signal,
    val hiddenFrom: Int,
    /** Applying it would take down the Shizuku session riding that same wire. */
    val carriesSession: Boolean,
)

/** An app on a switched-on list, for its own grace. */
private data class GraceApp(val packageName: String, val label: String)

private data class HidingPage(
    val rows: List<ModeRow>,
    val restartOnOpen: Boolean,
    val defaultGrace: Grace,
    val overrides: Map<String, Grace>,
    val apps: List<GraceApp>,
    val holdNotification: Boolean,
    val exactAlarms: Boolean,
)

private sealed interface GraceDialog {
    data object Default : GraceDialog

    data class ForApp(val app: GraceApp) : GraceDialog
}

private fun readPage(context: Context): HidingPage {
    val pm = context.packageManager
    return HidingPage(
        rows =
            Signal.entries.map { signal ->
                ModeRow(
                    signal = signal,
                    hiddenFrom = HidingLists.appsFor(signal).size,
                    carriesSession = Hiding.carriesSession(signal),
                )
            },
        restartOnOpen = HidingOpening.isRestartOnOpenEnabled(),
        defaultGrace = HidingGraceSettings.default(),
        overrides = HidingGraceSettings.overrides(),
        apps =
            HidingLists.appsOnLists()
                .map { app ->
                    val label =
                        runCatching { pm.getApplicationInfo(app, 0).loadLabel(pm).toString() }
                            .getOrNull()
                            ?.takeIf { it.isNotBlank() } ?: app
                    GraceApp(app, label)
                }
                .sortedBy { it.label.lowercase() },
        holdNotification = HidingGraceSettings.isNotificationOn(),
        exactAlarms =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() != false,
    )
}

/** Hiding's one home, a page of Settings: the settings to hide, each opening its list, then how hiding behaves. */
@Composable
internal fun HidingSection(onOpenDetail: (Detail) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var page by remember { mutableStateOf<HidingPage?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf<GraceDialog?>(null) }

    // The lists have switches too, and the alarm grant is given in Android's settings, so re-read on return.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    LaunchedEffect(refresh) {
        page =
            withContext(Dispatchers.IO) {
                // Most people reach hiding here first, so the grants are asked for quietly.
                HidingGrants.ensureQuietly()
                readPage(context)
            }
    }

    /** The control moves with the tap and the read-back settles it; the watch picks the change up at once. */
    fun write(change: (HidingPage) -> HidingPage, apply: () -> Unit) {
        page = page?.let(change)
        scope.launch {
            withContext(Dispatchers.IO) {
                apply()
                HidingWatchService.refresh(context)
            }
            refresh++
        }
    }

    val current = page ?: return

    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        SectionHeader(stringResource(R.string.hiding_signals))
        SignalRows(current.rows, onOpenDetail)

        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = { PageIcon(Icons.Outlined.RestartAlt) },
                    headlineContent = { Text(stringResource(R.string.hiding_restart_on_open)) },
                    supportingContent = { Text(stringResource(R.string.hiding_restart_on_open_summary)) },
                    switchState = current.restartOnOpen,
                    onSwitchChange = { checked ->
                        write({ it.copy(restartOnOpen = checked) }, { HidingOpening.setRestartOnOpen(checked) })
                    },
                )
            }
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = { PageIcon(Icons.Outlined.History) },
                    headlineContent = { Text(stringResource(R.string.hiding_grace)) },
                    supportingContent = { Text(graceSummary(current.defaultGrace)) },
                    trailingContent = { Chevron() },
                    onClick = { dialog = Default },
                )
            }
            if (!current.exactAlarms) {
                item {
                    SegmentedListItem(
                        centerSlots = true,
                        leadingContent = { PageIcon(Icons.Outlined.Info) },
                        headlineContent = {
                            Text(
                                stringResource(R.string.hiding_exact_alarm_needed),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        trailingContent = { Chevron() },
                        onClick = { openExactAlarmSettings(context) },
                    )
                }
            }
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = { PageIcon(Icons.Outlined.MonitorHeart) },
                    headlineContent = { Text(stringResource(R.string.hiding_hold_notification)) },
                    supportingContent = { Text(stringResource(R.string.hiding_hold_notification_summary)) },
                    switchState = current.holdNotification,
                    onSwitchChange = { checked ->
                        write({ it.copy(holdNotification = checked) }, { HidingGraceSettings.setNotification(checked) })
                    },
                )
            }
        }

        SectionHeader(stringResource(R.string.hiding_grace_per_app), Modifier.padding(top = 12.dp))
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            if (current.apps.isEmpty()) {
                item { SegmentedListItem(headlineContent = { Text(stringResource(R.string.hiding_grace_no_apps)) }) }
            }
            current.apps.forEach { app ->
                item {
                    val own = current.overrides[app.packageName]
                    SegmentedListItem(
                        centerSlots = true,
                        headlineContent = { Text(app.label) },
                        supportingContent = {
                            Text(
                                if (own == null) {
                                    stringResource(R.string.hiding_grace_default, graceLabel(current.defaultGrace))
                                } else {
                                    graceLabel(own)
                                }
                            )
                        },
                        trailingContent = { Chevron() },
                        onClick = { dialog = GraceDialog.ForApp(app) },
                    )
                }
            }
        }
    }

    when (val open = dialog) {
        null -> Unit
        Default ->
            GracePickerDialog(
                title = stringResource(R.string.hiding_grace),
                selected = current.defaultGrace,
                appDefault = null,
                onDismiss = { dialog = null },
            ) { grace ->
                dialog = null
                // A default is always a grace; null is only offered per app.
                if (grace != null) write({ it.copy(defaultGrace = grace) }, { HidingGraceSettings.setDefault(grace) })
            }
        is ForApp ->
            GracePickerDialog(
                title = open.app.label,
                selected = current.overrides[open.app.packageName],
                appDefault = current.defaultGrace,
                onDismiss = { dialog = null },
            ) { grace ->
                dialog = null
                val app = open.app.packageName
                write(
                    { it.copy(overrides = if (grace == null) it.overrides - app else it.overrides + (app to grace)) },
                    { HidingGraceSettings.setOverride(app, grace) },
                )
            }
    }
}

@Composable
private fun SignalRows(rows: List<ModeRow>, onOpenDetail: (Detail) -> Unit) {
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        rows.forEach { row ->
            val feature = AppToggleFeature.entries.firstOrNull { it.signal == row.signal }
            val detail = feature?.let { Detail.of(it) }
            item {
                SegmentedListItem(
                    modifier = detail?.let { Modifier.televisionReturnFocus(it) } ?: Modifier,
                    centerSlots = true,
                    leadingContent = { feature?.let { FeaturePlateIcon(it.icon) } },
                    headlineContent = { Text(stringResource(row.signal.labelRes)) },
                    supportingContent = {
                        Column {
                            Text(stringResource(R.string.hiding_hidden_count, row.hiddenFrom))
                            // Over this wire, the mode can do nothing.
                            if (row.carriesSession) {
                                Text(
                                    stringResource(
                                        if (row.signal == WIRELESS_DEBUGGING) {
                                            R.string.hiding_carries_session_wireless
                                        } else {
                                            R.string.hiding_carries_session_usb
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    trailingContent = { Chevron() },
                    onClick = detail?.let { { onOpenDetail(it) } },
                    focusableOnTelevision = false,
                )
            }
        }
    }
}

@Composable
private fun graceLabel(grace: Grace): String =
    when (grace) {
        Off -> stringResource(R.string.off)
        is For -> pluralStringResource(R.plurals.hiding_grace_minutes, grace.minutes.value, grace.minutes.value)
    }

@Composable
private fun graceSummary(grace: Grace): String =
    when (grace) {
        Off -> stringResource(R.string.hiding_grace_off_summary)
        is For -> stringResource(R.string.hiding_grace_summary, graceLabel(grace))
    }

/** Off at the slider's left end, then each minute up to the cap. */
private fun graceAt(position: Int): Grace = GraceMinutes.of(position)?.let(Grace::For) ?: Grace.Off

private fun Grace.position(): Int =
    when (this) {
        Off -> 0
        is For -> minutes.value
    }

/**
 * A grace on a slider. Per app ([appDefault] given), a switch first hands the choice to the default, and confirming
 * with it on picks null.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GracePickerDialog(
    title: String,
    selected: Grace?,
    appDefault: Grace?,
    onDismiss: () -> Unit,
    onConfirm: (Grace?) -> Unit,
) {
    var position by remember { mutableIntStateOf((selected ?: appDefault ?: Grace.Off).position()) }
    var useDefault by remember { mutableStateOf(appDefault != null && selected == null) }
    val chosen = graceAt(position)
    ConfirmDialog(
        title = title,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(if (useDefault) null else chosen) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (appDefault != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.hiding_grace_default, graceLabel(appDefault)),
                        modifier = Modifier.weight(1f),
                    )
                    ExpressiveSwitch(checked = useDefault, onCheckedChange = { useDefault = it })
                }
            }
            Text(
                graceLabel(if (useDefault && appDefault != null) appDefault else chosen),
                style = MaterialTheme.typography.headlineSmall,
            )
            val sliderState =
                remember {
                    SliderState(
                        value = position.toFloat(),
                        // One stop per minute between Off and the cap.
                        steps = GraceMinutes.MAX - 1,
                        trackRange = 0f..GraceMinutes.MAX.toFloat(),
                    )
                }
            Slider(
                state = sliderState,
                onValueChange = { position = it.roundToInt() },
                enabled = !useDefault,
            )
        }
    }
}

@Composable
private fun PageIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Chevron() {
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val _ = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
