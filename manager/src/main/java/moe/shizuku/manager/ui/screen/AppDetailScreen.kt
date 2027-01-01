@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.files.AppDataArchive
import moe.shizuku.manager.files.FileOperations
import moe.shizuku.manager.manage.AppChange
import moe.shizuku.manager.manage.AppDetail
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.AppOp
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.AppPermission
import moe.shizuku.manager.manage.OpMode
import moe.shizuku.manager.manage.PackageTools
import moe.shizuku.manager.manage.Presence
import moe.shizuku.manager.manage.RotationMode
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.manage.StandbyBucket
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppStatusLabels
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.ChoiceRow
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ProgressDialog
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SectionHeader
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedColumnScope
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.component.WatchDialogPanel
import moe.shizuku.manager.ui.component.statusChipMinWidth
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.ui.line
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.beyondScreens

private class PendingConfirm(
    @param:StringRes val title: Int,
    @param:StringRes val message: Int,
    val name: String,
    @param:StringRes val done: Int,
    val action: () -> Boolean,
)

private data class DataJob(
    val packageName: String,
    val export: Boolean,
    val progress: FileOperations.Progress?,
)

/** One at a time, and not a screen's: it goes on when the page is left or drawn anew. */
private object DataJobs {
    var current by mutableStateOf<DataJob?>(null)
    var isCancelled by mutableStateOf(false)
}

private val ArchiveMimeTypes =
    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")

@Stable
private class AppDetailState(
    private val context: Context,
    private val scope: CoroutineScope,
    val app: UserPackage,
    private val onChanged: () -> Unit,
) {
    /** For what is the package's in every user: rotation, the battery allow-list, the data archive. */
    val packageName: String
        get() = app.packageName

    val snackbarHostState = SnackbarHostState()
    var detail by mutableStateOf<AppDetail?>(null)
    var loading by mutableStateOf(true)
    var version by mutableIntStateOf(0)
    private var acting by mutableStateOf(false)
    val busy: Boolean
        get() = acting || DataJobs.current != null

    var confirmGrant by mutableStateOf<AppPermission?>(null)
    var opPicker by mutableStateOf<AppOp?>(null)
    var rotationPicker by mutableStateOf(false)
    var bucketPicker by mutableStateOf(false)
    var confirm by mutableStateOf<PendingConfirm?>(null)
    var pendingImport by mutableStateOf<Uri?>(null)

    /** Set when Android did not remove the app, for the offer to disable it. */
    var uninstallRefused by mutableStateOf<AppChange.Refused?>(null)

    suspend fun load() {
        loading = detail == null
        detail = withContext(Dispatchers.IO) { PackageTools.loadDetail(context, app) }
        loading = false
    }

    private fun report(ok: Boolean, @StringRes success: Int) {
        scope.launch {
            snackbarHostState.showSnackbar(context.getString(if (ok) success else R.string.app_action_failed))
        }
    }

    /** Re-reads the app afterwards, so the screen shows what the platform reports rather than what was asked. */
    fun runAction(@StringRes done: Int, block: (Context) -> Boolean) {
        scope.launch {
            acting = true
            val ok = withContext(Dispatchers.IO) { runCatching { block(context) }.getOrDefault(false) }
            acting = false
            version++
            onChanged()
            // The dialog says it, and offers more.
            if (uninstallRefused == null) report(ok, done)
        }
    }

    fun changePermission(permission: AppPermission, grant: Boolean) {
        runAction(if (grant) R.string.app_permission_granted else R.string.app_permission_revoked) {
            PackageTools.setPermission(it, app, permission.name, grant)
        }
    }

    fun changeRotationMode(mode: RotationMode) {
        scope.launch {
            acting = true
            val changed =
                withContext(Dispatchers.IO) {
                    runCatching { RotationOverride.setMode(packageName, mode) }.getOrDefault(false)
                }
            withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
            acting = false
            version++
            onChanged()
            report(changed, R.string.app_rotation_changed)
        }
    }

    fun ask(@StringRes message: Int, @StringRes done: Int, action: (Context) -> Boolean) {
        confirm =
            PendingConfirm(
                title = R.string.are_you_sure,
                message = message,
                name = detail?.label ?: packageName,
                done = done,
            ) {
                action(context)
            }
    }

    /** The page's own text promises that the data stays. */
    fun uninstall(): Boolean {
        val came = PackageTools.uninstallForUser(context, app, keepsData = true)
        uninstallRefused = came as? AppChange.Refused
        return came is Done
    }

    /** The archive code reads the cancel flag between chunks, so cancelling never stops mid zip entry. */
    fun startDataJob(export: Boolean, uri: Uri) {
        if (busy) return
        DataJobs.isCancelled = false
        DataJobs.current = DataJob(packageName, export, null)
        beyondScreens.launch {
            val onProgress = { progress: FileOperations.Progress ->
                DataJobs.current = DataJob(packageName, export, progress)
            }
            try {
                val outcome =
                    if (export) {
                        AppDataArchive.export(
                            context.applicationContext,
                            packageName,
                            uri,
                            onProgress = onProgress,
                            cancelled = { DataJobs.isCancelled },
                        )
                    } else {
                        AppDataArchive.import(
                            context.applicationContext,
                            packageName,
                            uri,
                            onProgress = onProgress,
                            cancelled = { DataJobs.isCancelled },
                        )
                    }
                val message =
                    when (outcome) {
                        is Done ->
                            context.getString(if (export) R.string.app_data_exported else R.string.app_data_imported)
                        is Failed ->
                            context.getString(
                                if (export) R.string.app_data_export_failed else R.string.app_data_import_failed,
                                outcome.message,
                            )
                        Cancelled -> context.getString(R.string.app_data_cancelled)
                    }
                // The page it was started from may be gone.
                Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
            } finally {
                DataJobs.current = null
            }
        }
    }

    fun beginExport(launch: (fileName: String) -> Unit) {
        if (busy) return
        scope.launch {
            acting = true
            val sections = withContext(Dispatchers.IO) { AppDataArchive.availableSections(packageName) }
            acting = false
            if (sections.isEmpty()) {
                snackbarHostState.showSnackbar(context.getString(R.string.app_data_none))
            } else {
                launch(AppDataArchive.fileName(packageName))
            }
        }
    }
}

/** One app, and what about it normally needs a computer: permissions, app ops, actions, battery and network. */
@Composable
fun AppDetailScreen(
    app: UserPackage,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnChanged by rememberUpdatedState(onChanged)
    val state = remember(app) { AppDetailState(context, scope, app) { currentOnChanged() } }
    val packageName = app.packageName

    LaunchedEffect(state, state.version) { state.load() }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) state.startDataJob(export = true, uri)
        }

    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) state.pendingImport = uri
        }

    val loaded = state.detail
    val label = loaded?.label ?: packageName

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(BarTitle.Text(label), navigation = BarNavigation.Back(onBack)) {
            // The settings page opens this user's copy only.
            if ((loaded == null || loaded.presence == Presence.INSTALLED) && app.isOwn()) {
                IconAction(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = stringResource(R.string.app_info),
                ) {
                    openAppInfo(context, packageName)
                }
            }
        }

        if (loaded == null) {
            if (state.loading) LoadingMessage() else EmptyMessage(stringResource(R.string.app_detail_missing))
        } else {
            AppDetailContent(
                app = loaded,
                state = state,
                bottomPadding = bottomPadding,
                onExport = { state.beginExport { exportLauncher.launch(it) } },
                onImport = { importLauncher.launch(ArchiveMimeTypes) },
            )
        }
    }

    AppDetailDialogs(state, label)
}

@Composable
private fun AppDetailContent(
    app: AppDetail,
    state: AppDetailState,
    bottomPadding: Dp,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    // Read, not remembered, so a server that comes or goes is picked up on the next recomposition.
    val running = ShizukuStateMachine.isRunning()
    val rotationOn = RotationOverride.isEnabled()
    val yes = stringResource(R.string.app_info_yes)
    val no = stringResource(R.string.app_info_no)

    ScrollingList(
        modifier = Modifier.fillMaxSize(),
        bottomPadding = bottomPadding,
        overlay = {
            SnackbarHost(
                hostState = state.snackbarHostState,
                modifier =
                    Modifier.align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding + 16.dp),
            )
        },
    ) {
        item { AppHeader(app, state.app) }
        permissionsSection(app, state, enabled = running && !state.busy)
        opsSection(app, state, running)
        rotationSection(app, state, enabled = running && !state.busy && rotationOn, rotationOn)
        actionsSection(app, state, enabled = running && !state.busy)
        // This app's file access reaches its own user's storage only.
        if (app.presence == Presence.INSTALLED && state.app.isOwn())
            dataSection(running, busy = state.busy, onExport, onImport)
        batterySection(app, state, running)
        networkSection(app, state, running)
        item { DetailSectionHeader(R.string.app_section_info) }
        item {
            SegmentedColumn {
                facts(app, yes, no).forEach { (label, value) ->
                    item {
                        SegmentedListItem(
                            headlineContent = { Text(stringResource(label)) },
                            supportingContent = { Text(value) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppHeader(app: AppDetail, copy: UserPackage) {
    val line = copy.line()
    val status =
        when {
            app.presence != Presence.INSTALLED -> R.string.manage_status_removed to ChipEmphasis.WARN
            app.suspended -> R.string.manage_status_suspended to ChipEmphasis.SOFT
            !app.enabled -> R.string.disabled to ChipEmphasis.SOFT
            app.systemApp -> R.string.system to ChipEmphasis.NONE
            else -> null
        }
    SegmentedColumn {
        item {
            SegmentedListItem(
                leadingContent = { AppIcon(app.packageName) },
                headlineContent = { Text(app.label) },
                supportingContent = { Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingContent = {
                    status?.let { (text, emphasis) ->
                        StatusChip(
                            stringResource(text),
                            minWidth = statusChipMinWidth(AppStatusLabels),
                            emphasis = emphasis,
                        )
                    }
                },
                centerSlots = true,
            )
        }
    }
}

private fun LazyListScope.permissionsSection(app: AppDetail, state: AppDetailState, enabled: Boolean) {
    item { DetailSectionHeader(R.string.app_section_permissions) }
    item { NoteCard(R.string.app_permissions_note) }

    if (app.permissions.isEmpty()) {
        item { NoteCard(R.string.app_permissions_none) }
        return
    }

    val privileged = app.permissions.filter { it.kind == PRIVILEGED }
    val runtime = app.permissions.filter { it.kind == RUNTIME }
    if (privileged.isNotEmpty()) {
        item {
            SegmentedColumn {
                privileged.forEach { permission ->
                    item {
                        AppPermissionRow(permission, enabled) { checked ->
                            // Only handing over adb-level power is confirmed.
                            if (checked && permission.dangerous) state.confirmGrant = permission
                            else state.changePermission(permission, checked)
                        }
                    }
                }
            }
        }
    }

    if (runtime.isNotEmpty()) {
        item { DetailSectionHeader(R.string.app_section_runtime) }
        item {
            SegmentedColumn {
                runtime.forEach { permission ->
                    item {
                        AppPermissionRow(permission, enabled) { checked -> state.changePermission(permission, checked) }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.opsSection(app: AppDetail, state: AppDetailState, running: Boolean) {
    item { DetailSectionHeader(R.string.app_ops) }
    item { NoteCard(R.string.app_ops_note) }

    if (!running || app.ops.isEmpty()) {
        item { NoteCard(R.string.app_ops_needs_shizuku) }
        return
    }
    item {
        SegmentedColumn {
            app.ops.forEach { op ->
                item {
                    PickerRow(
                        headline = op.label,
                        supporting = op.note,
                        value = modeLabel(op.mode),
                        changed = op.mode != DEFAULT,
                        enabled = !state.busy,
                        onClick = { state.opPicker = op },
                    )
                }
            }
        }
    }
}

/** Absent without Android 16's per-app rotation, rather than offering a choice that cannot work. */
private fun LazyListScope.rotationSection(
    app: AppDetail,
    state: AppDetailState,
    enabled: Boolean,
    rotationOn: Boolean,
) {
    val rotationMode = app.rotationMode ?: return
    item { DetailSectionHeader(R.string.rotation) }
    item {
        SegmentedColumn {
            item {
                PickerRow(
                    headline = stringResource(R.string.rotation_mode_title),
                    supporting =
                        stringResource(if (rotationOn) rotationMode.noteRes else R.string.rotation_gate_disabled),
                    value = stringResource(rotationMode.labelRes),
                    changed = rotationMode != OFF,
                    enabled = enabled,
                    onClick = { state.rotationPicker = true },
                )
            }
        }
    }
}

@Composable
private fun PickerRow(
    headline: String,
    supporting: String?,
    value: String,
    changed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    SegmentedListItem(
        headlineContent = { Text(headline) },
        supportingContent = supporting?.let { note -> { Text(note) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    value,
                    style = MaterialTheme.typography.labelLarge,
                    color =
                        if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        onClick = onClick,
        enabled = enabled,
        centerSlots = true,
    )
}

private fun LazyListScope.actionsSection(app: AppDetail, state: AppDetailState, enabled: Boolean) {
    item { DetailSectionHeader(R.string.app_section_actions) }
    if (app.presence == Presence.DATA_ONLY) {
        item { NoteCard(R.string.app_only_data_left) }
        return
    }
    item {
        SegmentedColumn {
            if (app.presence == Presence.RESTORABLE) {
                item {
                    ActionRow(R.string.app_action_restore, R.string.app_action_restore_note, enabled) {
                        state.runAction(R.string.app_action_restore) {
                            PackageTools.restoreSystemApp(it, state.app)
                        }
                    }
                }
            } else {
                InstalledAppActions(app, state, enabled)
            }
        }
    }
}

@Composable
private fun SegmentedColumnScope.InstalledAppActions(app: AppDetail, state: AppDetailState, enabled: Boolean) {
    val copy = state.app
    item {
        ActionRow(R.string.force_stop, R.string.app_action_force_stop_note, enabled) {
            state.runAction(R.string.force_stop) { PackageTools.forceStop(copy) }
        }
    }
    item {
        val suspend = if (app.suspended) R.string.app_action_unsuspend else R.string.app_action_suspend
        ActionRow(suspend, R.string.app_action_suspend_note, enabled) {
            state.runAction(suspend) { PackageTools.setSuspended(copy, !app.suspended) }
        }
    }
    // Disabling a system app is how a device stops booting; offered only for user apps, or to undo.
    if (!app.systemApp || !app.enabled) {
        item {
            ActionRow(
                if (app.enabled) R.string.app_action_disable else R.string.enable,
                R.string.app_action_disable_note,
                enabled,
            ) {
                if (app.enabled) {
                    state.ask(R.string.app_confirm_disable, R.string.app_action_disable) {
                        PackageTools.setDisabled(it, copy, true)
                    }
                } else {
                    state.runAction(R.string.enable) { PackageTools.setDisabled(it, copy, false) }
                }
            }
        }
    }
    item {
        ActionRow(R.string.app_action_clear_data, R.string.app_action_clear_data_note, enabled) {
            state.ask(R.string.app_confirm_clear_data, R.string.app_action_clear_data) {
                PackageTools.clearData(copy)
            }
        }
    }
    item {
        ActionRow(R.string.app_action_uninstall, R.string.app_action_uninstall_note, enabled) {
            state.ask(R.string.app_confirm_uninstall, R.string.app_action_uninstall) { state.uninstall() }
        }
    }
}

private fun LazyListScope.dataSection(running: Boolean, busy: Boolean, onExport: () -> Unit, onImport: () -> Unit) {
    item { DetailSectionHeader(R.string.app_section_data) }
    if (!running) {
        item { NoteCard(R.string.app_data_needs_shizuku) }
        return
    }
    item { NoteCard(R.string.app_data_note) }
    item {
        SegmentedColumn {
            item { ActionRow(R.string.app_data_export, R.string.app_data_export_note, !busy, onExport) }
            item { ActionRow(R.string.app_data_import, R.string.app_data_import_note, !busy, onImport) }
        }
    }
}

private fun LazyListScope.batterySection(app: AppDetail, state: AppDetailState, running: Boolean) {
    item { DetailSectionHeader(R.string.battery) }
    if (!running) {
        item { NoteCard(R.string.app_battery_needs_shizuku) }
        return
    }
    item {
        SegmentedColumn {
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.standby_bucket)) },
                    supportingContent = {
                        Text(app.bucket?.let { stringResource(it.label) } ?: stringResource(R.string.status_value_none))
                    },
                    trailingContent = {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = { state.bucketPicker = true },
                    enabled = !state.busy,
                    centerSlots = true,
                )
            }
            item {
                SwitchRow(
                    headline = stringResource(R.string.app_battery_unrestricted),
                    supporting = stringResource(R.string.app_battery_unrestricted_note),
                    checked = app.batteryUnrestricted,
                    enabled = !state.busy,
                ) { checked ->
                    state.runAction(R.string.app_battery_unrestricted) {
                        PackageTools.setBatteryUnrestricted(state.packageName, checked)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.networkSection(app: AppDetail, state: AppDetailState, running: Boolean) {
    item { DetailSectionHeader(R.string.app_section_network) }
    val blocked = app.networkBlocked
    when {
        !running -> item { NoteCard(R.string.app_network_needs_shizuku) }
        // The firewall chain is Android 13+.
        blocked == null -> item { NoteCard(R.string.app_network_unsupported) }
        else ->
            item {
                SegmentedColumn {
                    item {
                        SwitchRow(
                            headline = stringResource(R.string.app_network_block),
                            supporting = stringResource(R.string.app_network_block_note),
                            checked = blocked,
                            enabled = !state.busy,
                        ) { checked ->
                            state.runAction(R.string.app_network_block) {
                                BlockedGates.settle(FIREWALL_GATE, state.app, checked) {
                                    AppFirewall.setNetworkBlocked(it, state.app, checked)
                                }
                            }
                        }
                    }
                }
            }
    }
}

@Composable
private fun SwitchRow(
    headline: String,
    supporting: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SegmentedListItem(
        // The switch is the stop on a TV, not the row around it.
        focusableOnTelevision = false,
        headlineContent = { Text(headline) },
        supportingContent = { Text(supporting) },
        trailingContent = {
            ExpressiveSwitch(
                // Keeps a TV's focus while busy or locked.
                focusableWhenDisabled = true,
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        },
        centerSlots = true,
    )
}

@Composable
private fun AppDetailDialogs(state: AppDetailState, label: String) {
    state.confirmGrant?.let { permission ->
        ConfirmDialog(
            title = stringResource(R.string.app_grant_confirm_title, permission.short, label),
            message = stringResource(R.string.app_grant_confirm_message),
            onDismiss = { state.confirmGrant = null },
            onConfirm = {
                state.confirmGrant = null
                state.changePermission(permission, true)
            },
            confirmLabel = stringResource(R.string.grant),
        )
    }

    state.uninstallRefused?.let { refused ->
        if (state.detail?.enabled == false) {
            // Nothing is left to offer.
            AppAlertDialog(
                onDismissRequest = { state.uninstallRefused = null },
                title = { Text(stringResource(R.string.app_uninstall_refused_title)) },
                text = { Text(refused.reason ?: label) },
                confirmButton = {
                    PillButton(onClick = { state.uninstallRefused = null }) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
            )
            return@let
        }
        val offer = stringResource(R.string.app_uninstall_refused, label)
        ConfirmDialog(
            title = stringResource(R.string.app_uninstall_refused_title),
            message = listOfNotNull(offer, refused.reason).joinToString("\n\n"),
            onDismiss = { state.uninstallRefused = null },
            onConfirm = {
                state.uninstallRefused = null
                state.runAction(R.string.app_action_disable) { PackageTools.setDisabled(it, state.app, true) }
            },
            confirmLabel = stringResource(R.string.app_action_disable),
        )
    }

    state.opPicker?.let { op ->
        ModeDialog(
            title = op.label,
            note = op.note.orEmpty(),
            current = op.mode,
            onDismiss = { state.opPicker = null },
        ) { mode ->
            state.opPicker = null
            state.runAction(R.string.app_op_set) { AppOps.setOp(state.app, op.name, mode) }
        }
    }

    if (state.rotationPicker) {
        RotationDialog(current = state.detail?.rotationMode ?: OFF, state = state)
    }

    if (state.bucketPicker) {
        BucketDialog(current = state.detail?.bucket, onDismiss = { state.bucketPicker = false }) { bucket ->
            state.bucketPicker = false
            state.runAction(R.string.standby_bucket) { PackageTools.setBucket(state.app, bucket) }
        }
    }

    state.confirm?.let { pending ->
        ConfirmDialog(
            title = stringResource(pending.title),
            message = stringResource(pending.message, pending.name),
            onDismiss = { state.confirm = null },
            onConfirm = {
                state.confirm = null
                state.runAction(pending.done) { pending.action() }
            },
            confirmLabel = stringResource(android.R.string.ok),
        )
    }

    state.pendingImport?.let { uri ->
        ConfirmDialog(
            title = stringResource(R.string.app_data_import_title),
            message = stringResource(R.string.app_data_import_message, label),
            onDismiss = { state.pendingImport = null },
            onConfirm = {
                state.pendingImport = null
                state.startDataJob(export = false, uri)
            },
            confirmLabel = stringResource(R.string.app_data_import_action),
        )
    }

    DataJobs.current
        ?.takeIf { it.packageName == state.packageName }
        ?.let { job -> DataJobDialog(job, onCancel = { DataJobs.isCancelled = true }) }
}

@Composable
private fun RotationDialog(current: RotationMode, state: AppDetailState) {
    AppAlertDialog(
        onDismissRequest = { state.rotationPicker = false },
        title = { Text(stringResource(R.string.rotation_mode_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RotationMode.entries.forEach { option ->
                    ChoiceRow(
                        selected = current == option,
                        label = stringResource(option.labelRes),
                        supporting = stringResource(option.noteRes),
                        onClick = {
                            state.rotationPicker = false
                            state.changeRotationMode(option)
                        },
                    )
                }
            }
        },
        confirmButton = {
            PillButtonQuiet(onClick = { state.rotationPicker = false }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
private fun DataJobDialog(job: DataJob, onCancel: () -> Unit) {
    ProgressDialog(
        title = stringResource(if (job.export) R.string.app_data_exporting else R.string.app_data_importing),
        fraction = job.progress?.fraction,
        onCancel = onCancel,
    ) {
        Text(
            job.progress?.name?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.app_data_preparing),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetailSectionHeader(@StringRes title: Int) {
    SectionHeader(stringResource(title), Modifier.padding(top = 20.dp, bottom = 4.dp))
}

@Composable
private fun NoteCard(@StringRes text: Int) {
    SegmentedCard(color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun AppPermissionRow(
    permission: AppPermission,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    // The full name under the short one: a row reading WRITE could be any of several.
    val supporting =
        permission.name +
            "\n" +
            if (permission.changeable) permission.protection
            else stringResource(R.string.app_permission_locked, permission.protection)
    SwitchRow(permission.short, supporting, permission.granted, enabled && permission.changeable, onToggle)
}

@Composable
private fun ActionRow(
    @StringRes label: Int,
    @StringRes note: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    SegmentedListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(stringResource(note)) },
        onClick = onClick,
        enabled = enabled,
    )
}

private fun facts(app: AppDetail, yes: String, no: String): List<Pair<Int, String>> =
    listOf(
            R.string.version to app.versionName?.let { "$it (${app.versionCode})" },
            R.string.uid to app.uid.takeIf { it != 0 }?.toString(),
            R.string.target_sdk to app.targetSdk.takeIf { it > 0 }?.toString(),
            R.string.app_info_min_sdk to app.minSdk.takeIf { it > 0 }?.toString(),
            R.string.app_info_abi to app.abi,
            R.string.app_info_data_dir to app.dataDir,
            R.string.app_info_signature to app.signature,
            R.string.app_info_installer to app.installer,
            R.string.installed to date(app.firstInstall),
            R.string.updated to date(app.lastUpdate),
            R.string.app_info_debuggable to if (app.debuggable) yes else no,
            R.string.app_info_backup to if (app.backupAllowed) yes else no,
            R.string.app_info_launcher to if (app.hasLauncher) yes else no,
        )
        .map { (label, value) -> label to (value?.takeIf { it.isNotBlank() } ?: "") }

private fun openAppInfo(context: Context, packageName: String) {
    val intent =
        Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val _ = runCatching { context.startActivity(intent) }
}

private fun date(millis: Long): String? =
    if (millis <= 0) null else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

@Composable
private fun modeLabel(mode: OpMode): String =
    stringResource(
        when (mode) {
            DEFAULT -> R.string.default_label
            ALLOW -> R.string.allow
            IGNORE -> R.string.app_op_mode_ignore
            DENY -> R.string.deny
        }
    )

/** One choice from radio rows, with an optional [note] above them. */
@Composable
private fun PickDialog(
    title: String,
    note: String?,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val confirm: @Composable () -> Unit = {
        PillButton(onClick = onConfirm, enabled = confirmEnabled) { Text(stringResource(android.R.string.ok)) }
    }
    val dismiss: @Composable () -> Unit = {
        PillButtonQuiet(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
    }
    if (LocalWatch.current) {
        WatchDialogPanel(title = title, onDismiss = onDismiss, confirmButton = confirm, dismissButton = dismiss) {
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(8.dp))
            }
            content()
        }
        return
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(12.dp))
                }
                content()
            }
        },
        confirmButton = confirm,
        dismissButton = dismiss,
    )
}

@Composable
private fun ModeDialog(
    title: String,
    note: String,
    current: OpMode,
    onDismiss: () -> Unit,
    onPick: (OpMode) -> Unit,
) {
    var selected by remember { mutableStateOf(current) }
    PickDialog(title, note, confirmEnabled = true, onConfirm = { onPick(selected) }, onDismiss = onDismiss) {
        OpMode.entries.forEach { mode ->
            ChoiceRow(
                selected = selected == mode,
                label = modeLabel(mode),
                onClick = { selected = mode },
            )
        }
    }
}

/** Only the buckets adb can assign; an exempted app starts with none selected and the reason above. */
@Composable
private fun BucketDialog(
    current: StandbyBucket?,
    onDismiss: () -> Unit,
    onPick: (StandbyBucket) -> Unit,
) {
    val options = StandbyBucket.entries.filter { it.settable }
    var selected by remember { mutableStateOf(current?.takeIf { it.settable }) }
    PickDialog(
        title = stringResource(R.string.standby_bucket),
        note = if (current == EXEMPTED) stringResource(R.string.app_bucket_exempted_note) else null,
        confirmEnabled = selected != null,
        onConfirm = { selected?.let(onPick) },
        onDismiss = onDismiss,
    ) {
        options.forEach { bucket ->
            ChoiceRow(
                selected = selected == bucket,
                label = stringResource(bucket.label),
                supporting = stringResource(bucket.note),
                onClick = { selected = bucket },
            )
        }
    }
}
