@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package moe.shizuku.manager.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.Manifest
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.home.showAccessibilityDialog
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.move.Move
import moe.shizuku.manager.move.MoveActivity
import moe.shizuku.manager.move.Mover
import moe.shizuku.manager.move.isUnderWay
import moe.shizuku.manager.move.newApp
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.settings.ByHandList
import moe.shizuku.manager.settings.PackageNameRow
import moe.shizuku.manager.settings.RemoveOldApp
import moe.shizuku.manager.start.AdbEnvironment
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.DeveloperScreens
import moe.shizuku.manager.start.StartConfigPolicy
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.start.StartFailureKind
import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.canWriteSecureSettings
import moe.shizuku.manager.start.developerOptions
import moe.shizuku.manager.start.isPermissionPermanentlyDenied
import moe.shizuku.manager.start.isUnderWay
import moe.shizuku.manager.start.labelRes
import moe.shizuku.manager.start.liveAdbEnvironment
import moe.shizuku.manager.start.liveAdbTransports
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.start.localHotspotPermission
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.needsLocalHotspotPermissionFor
import moe.shizuku.manager.start.needsLocalNetworkPermissionFor
import moe.shizuku.manager.start.openAdbPortAndStart
import moe.shizuku.manager.start.openAppSettings
import moe.shizuku.manager.start.startMethodLabelRes
import moe.shizuku.manager.start.stillInTheWay
import moe.shizuku.manager.start.turnDeveloperOptionsOn
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.StopQuestion
import moe.shizuku.manager.stop.StopRun
import moe.shizuku.manager.ui.component.AutoSizeText
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.ErrorActionButton
import moe.shizuku.manager.ui.component.ErrorCard
import moe.shizuku.manager.ui.component.ExpressiveCard
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.UpdateDialog
import moe.shizuku.manager.ui.component.stopWarning
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.ui.theme.LocalAmoledTheme
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.PermissionOwnership
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.beyondScreens
import moe.shizuku.manager.utils.permissionOwnership
import moe.shizuku.manager.utils.readSelinuxMode
import rikka.core.util.ClipboardUtils
import rikka.shizuku.Shizuku

private enum class DebugSwitch(
    val lab: CoreSwitch,
    val off: AdbEnvironment.Event,
    val restorable: StartConfigPolicy.Restorable?,
    val icon: ImageVector,
    @param:StringRes val label: Int,
) {
    DEVELOPER_OPTIONS(
        CoreSwitch.DEVELOPER_OPTIONS,
        AdbEnvironment.Event.DeveloperOptions(on = false),
        null,
        Icons.Rounded.Code,
        R.string.developer_options,
    ),
    USB_DEBUGGING(
        CoreSwitch.USB_DEBUGGING,
        AdbEnvironment.Event.UsbDebugging(on = false),
        StartConfigPolicy.Restorable.USB_DEBUGGING,
        Icons.Rounded.Usb,
        R.string.usb_debugging,
    ),
    WIRELESS_DEBUGGING(
        CoreSwitch.WIRELESS_DEBUGGING,
        AdbEnvironment.Event.WirelessDebugging(on = false),
        StartConfigPolicy.Restorable.WIRELESS_DEBUGGING,
        Icons.Rounded.Wifi,
        R.string.wireless_debugging,
    ),
}

@Stable
private class HomeState(
    private val context: Context,
    private val scope: CoroutineScope,
    val stop: StopRun,
) {
    var running by mutableStateOf(ShizukuStateMachine.isRunning())
    var uid by mutableStateOf(serverUid(running))
    var serverKind by mutableStateOf<ServerKind>(NOT_RUNNING)
    var batteryIgnored by mutableStateOf(SettingsHelper.isIgnoringBatteryOptimizations(context))
    var permissionOwner by mutableStateOf<PermissionOwnership>(Ours)
    // Only the warning put away is hidden, so an ownership that changes still comes up.
    var permissionWarningDismissed by mutableStateOf<PermissionOwnership?>(null)
    var updateOffer by mutableStateOf<UpdateHelper.Release?>(null)
    var updateDialogOpen by mutableStateOf(false)
    var handedOverBy by mutableStateOf(ShizukuSettings.getHandedOverBy())
    var startMethod by mutableStateOf(ShizukuSettings.getStartMethod())
    var developerOptions by mutableStateOf(developerOptions())
    // Android 17 redacts these and reading them asks the shell, so they start off and are read on Dispatchers.IO.
    val switches = mutableStateMapOf<DebugSwitch, Boolean>().apply { DebugSwitch.entries.forEach { put(it, false) } }
    var pendingStopToggle by mutableStateOf<Pair<DebugSwitch, List<AdbEnvironment.Loss>>?>(null)
    var hidingActive by mutableStateOf(false)
    var accessPaused by mutableStateOf(false)
    // Whether the last start from this screen was the Without Wi-Fi card, whose start says it can take minutes.
    var startedWithoutNetwork by mutableStateOf(false)
    var selinuxRes by mutableStateOf<Int?>(null)
    var seccompRes by mutableStateOf<Int?>(null)
    var diagnostics by mutableStateOf("")
    var transport by mutableStateOf("")

    /**
     * The same call the tiles use, read back so the button shows what the platform ended up with. With Shizuku stopped
     * the redacted read has no answer, so a tap flips what the button shows rather than doing nothing.
     */
    private fun toggleSwitch(switch: DebugSwitch) {
        val shown = switches.getValue(switch)
        scope.launch {
            val now =
                withContext(Dispatchers.IO) {
                    val current = switch.lab.isOn() ?: shown
                    switch.lab.apply(context, !current)
                    switch.lab.isOn()
                }
            switches[switch] = now ?: shown
            switch.lab.announce(context, now)
        }
    }

    fun offerSwitch(switch: DebugSwitch) {
        val losses =
            if (switches.getValue(switch)) {
                context
                    .liveAdbEnvironment(
                        switches.getValue(USB_DEBUGGING),
                        switches.getValue(WIRELESS_DEBUGGING),
                    )
                    .lossesFrom(switch.off)
            } else {
                emptyList()
            }
        if (losses.isNotEmpty()) {
            pendingStopToggle = switch to losses
        } else {
            toggleSwitch(switch)
        }
    }

    fun confirmStopToggle(switch: DebugSwitch) {
        pendingStopToggle = null
        toggleSwitch(switch)
    }

    /** An unreadable switch keeps the state its button already shows. */
    suspend fun readDebugSwitches() =
        withContext(Dispatchers.IO) {
            DebugSwitch.entries.forEach { switches[it] = it.lab.isOn() ?: switches.getValue(it) }
        }

    suspend fun refresh() {
        ShizukuStateMachine.update()
        running = ShizukuStateMachine.isRunning()
        batteryIgnored = SettingsHelper.isIgnoringBatteryOptimizations(context)
        developerOptions = developerOptions()
        // The watch also runs for force dark and for lists switched off; only armed, live hiding makes the note true.
        hidingActive = HidingWatchService.isRunning() && HidingLists.isActive()
        clearSettledStartStatus(running)

        readDebugSwitches()
        withContext(Dispatchers.IO) {
            accessPaused = running && AuthorizationManager.accessState()?.policy?.paused == true
            uid = serverUid(running)
            serverKind = liveServerKind()
            transport =
                if (serverKind == ADB) {
                    context.liveAdbTransports()
                } else {
                    context.getString(R.string.status_value_none)
                }
            startMethod = ShizukuSettings.getStartMethod()
            val (selinux, seccomp) = readDeviceStatus()
            selinuxRes = selinux
            seccompRes = seccomp
            diagnostics =
                buildDiagnostics(
                    context,
                    DiagnosticsInput(
                        running = running,
                        uid = uid,
                        method = startMethod,
                        hidingActive = hidingActive,
                        batteryIgnored = batteryIgnored,
                    ),
                )
        }
    }

    private var refreshJob: Job? = null

    fun refreshLater() {
        refreshJob?.cancel()
        refreshJob = scope.launch { refresh() }
    }

    fun turnDeveloperOptionsBackOn() {
        scope.launch {
            turnDeveloperOptionsOn(context)
            refreshLater()
        }
    }

    suspend fun checkForUpdate() {
        val offer = runCatching { if (UpdateHelper.mayCheckByItself()) UpdateHelper.newOffer() else null }.getOrNull()
        updateOffer = offer
    }

    fun putHandoverNoteAway() {
        ShizukuSettings.setHandedOverBy(null)
        handedOverBy = null
    }

    fun resumeAccess() {
        scope.launch {
            accessPaused =
                withContext(Dispatchers.IO) {
                    val _ = AuthorizationManager.setAccessPaused(false)
                    AuthorizationManager.accessState()?.policy?.paused == true
                }
        }
    }

    fun update(release: UpdateHelper.Release) {
        release.newApp()?.let {
            updateDialogOpen = false
            MoveActivity.offer(context, it)
            return
        }
        beyondScreens.launch {
            try {
                val _ = runCatching { UpdateHelper.update(release) }
            } finally {
                updateDialogOpen = false
            }
        }
    }
}

internal fun serverUid(running: Boolean): Int? =
    if (running) runCatching { Shizuku.requireServer().uid }.getOrNull() else null

/**
 * Drops a start status with nothing left to report: a start that is running, or a failure whose cause was dealt with
 * while the app was away (this runs on resume, right after somebody has done what the message asked).
 */
internal fun clearSettledStartStatus(running: Boolean, isStartInFlight: Boolean = AdbStartRun.inFlight) {
    val status = StartStatusReporter.status.value
    if (running) {
        // A restart searches, and may wait for the user, beside the server that it replaces.
        if (!status.isUnderWay || !isStartInFlight) StartStatusReporter.clear()
        return
    }
    if (
        status is Failed &&
            !status.kind.stillInTheWay(
                wifiConnected = EnvironmentUtils.isWifiConnected(),
                wirelessDebugging = EnvironmentUtils.wirelessDebuggingState(),
                adbPort = EnvironmentUtils.getAdbTcpPort(),
            )
    ) {
        Log.event(AppEvent(START_FAILURE_DROPPED))
        StartStatusReporter.clear()
    }
}

/** A start asked for on this page. */
private enum class StartRequest {
    START,
    RESTART,
    WIRELESS,
    LOOPBACK,
    ROOT,
    OPEN_ADB_PORT;

    fun method(): ShizukuSettings.StartMethod =
        when (this) {
            START,
            RESTART -> ShizukuSettings.getStartMethod()
            WIRELESS -> ShizukuSettings.StartMethod.WIRELESS
            LOOPBACK -> ShizukuSettings.StartMethod.LOOPBACK
            ROOT -> ShizukuSettings.StartMethod.ROOT
            OPEN_ADB_PORT -> ShizukuSettings.StartMethod.USB
        }
}

/**
 * Asks for the runtime permissions a start needs before running it (Android 16+ local-network discovery, Android 13+
 * local-only hotspot), so a fresh install does not fail with only a denial in the log.
 */
@Composable
private fun rememberStartWithPermissions(begin: (StartRequest) -> Unit): (StartRequest) -> Unit {
    val context = LocalContext.current
    // Saved: the activity may be drawn anew while Android asks.
    var pending by rememberSaveable { mutableStateOf<StartRequest?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val request = pending
            pending = null
            val permanentlyDenied =
                results.filterValues { !it }.keys.firstOrNull { context.isPermissionPermanentlyDenied(it) }
            if (permanentlyDenied != null) {
                Toast.makeText(context, R.string.permissions_open_settings_hint, Toast.LENGTH_LONG).show()
                context.openAppSettings()
                return@rememberLauncherForActivityResult
            }
            // A denial still starts: the failure card then explains it, rather than the tap doing nothing.
            request?.let(begin)
        }
    return { request ->
        val method = request.method()
        val missing =
            listOfNotNull(
                    localNetworkPermission()?.takeIf { context.needsLocalNetworkPermissionFor(method) },
                    localHotspotPermission()?.takeIf { context.needsLocalHotspotPermissionFor(method) },
                )
                .distinct()
        if (missing.isEmpty()) {
            begin(request)
        } else {
            pending = request
            launcher.launch(missing.toTypedArray())
        }
    }
}

@Composable
private fun HomeStateEffects(state: HomeState) {
    val context = LocalContext.current
    DisposableEffect(state) {
        val listener: (ShizukuStateMachine.State) -> Unit = { state.refreshLater() }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            CoreSwitch.platformSettingChanges(context).collect { state.readDebugSwitches() }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state.refreshLater()
        // What clears this is the platform re-reading the declaration or a reboot, so it is asked on every resume.
        state.permissionOwner = readPermissionOwnership(context)
    }

    LaunchedEffect(Unit) { state.checkForUpdate() }
}

@Composable
fun HomeScreen(bottomPadding: Dp, onPickRoot: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stop = viewModel<StopRun>()
    val state = remember { HomeState(context, scope, stop) }
    var showAdbCommand by remember { mutableStateOf(false) }
    val startStatus by StartStatusReporter.status.collectAsState()
    LaunchedEffect(startStatus) {
        if (!startStatus.isUnderWay) state.startedWithoutNetwork = false
    }

    // A failed handshake is the only way to learn the device is not paired, so the pairing flow opens itself; if it
    // cannot be shown, the card stays with its Pair button.
    LaunchedEffect(startStatus) {
        if ((startStatus as? Failed)?.kind == PAIRING) {
            runCatching { context.showAccessibilityDialog() }.onSuccess { StartStatusReporter.clear() }
        }
    }
    HomeStateEffects(state)

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(BarTitle.Text(stringResource(R.string.app_name)))

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            HomeList(
                state = state,
                startStatus = startStatus,
                listState = listState,
                bottomPadding = bottomPadding,
                onPickRoot = {
                    // How the start goes is said at the top.
                    listState.requestScrollToItem(0)
                    onPickRoot()
                },
                onShowAdbCommand = { showAdbCommand = true },
            )

            ScrollToTopButton(
                listState = listState,
                bottomPadding = bottomPadding,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }

    if (showAdbCommand) {
        AdbCommandDialog(onDismiss = { showAdbCommand = false })
    }

    stop.question?.let { mark -> StopQuestion(mark, stop) { stop.close() } }

    val offer = state.updateOffer
    if (state.updateDialogOpen && offer != null) {
        val installProgress by UpdateHelper.installProgress.collectAsState()
        UpdateDialog(
            release = offer,
            installProgress = installProgress,
            onUpdate = { state.update(offer) },
            onDismiss = { state.updateDialogOpen = false },
        )
    }
}

@Composable
private fun HomeList(
    state: HomeState,
    startStatus: StartStatus,
    listState: LazyListState,
    bottomPadding: Dp,
    onPickRoot: () -> Unit,
    onShowAdbCommand: () -> Unit,
) {
    val context = LocalContext.current
    val move by Mover.move.collectAsState()
    val diagnosticsTitle = stringResource(R.string.diagnostics_title)
    val startWith: (ShizukuSettings.StartMethod) -> Unit = { method ->
        val _ =
            ShizukuReceiverStarter.start(
                context,
                userInitiated = true,
                startMethod = method,
                trigger = HOME_METHOD,
            )
    }
    val startWithPermissions = rememberStartWithPermissions { request ->
        when (request) {
            START -> ShizukuReceiverStarter.start(context, userInitiated = true, trigger = HOME_START)
            RESTART ->
                ShizukuReceiverStarter.start(
                    context,
                    forceStart = true,
                    userInitiated = true,
                    trigger = HOME_RESTART,
                )
            WIRELESS,
            LOOPBACK,
            ROOT -> startWith(request.method())
            OPEN_ADB_PORT -> openAdbPortAndStart(context)
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        // Other apps look Shizuku up by this permission, so where Android says it lives is worth saying once.
        val ownership = state.permissionOwner
        if (ownership !is Ours && ownership != state.permissionWarningDismissed) {
            item { PermissionWarningCard(ownership, onDismiss = { state.permissionWarningDismissed = ownership }) }
        }

        val unfinished = move?.takeIf(Move::isUnderWay)
        if (unfinished != null) {
            item {
                ActionNote(
                    text = stringResource(R.string.move_unfinished, unfinished.app.versionName),
                    action = stringResource(R.string.continue_label),
                    onAction = { MoveActivity.open(context) },
                )
            }
        } else {
            state.updateOffer?.let { offer ->
                item {
                    ActionNote(
                        text = stringResource(R.string.update_available_version, offer.version.toString()),
                        action = stringResource(R.string.update_whats_new),
                        onAction = { state.updateDialogOpen = true },
                    )
                }
            }
        }

        state.handedOverBy?.let { from ->
            item { HandoverNote(from, onDone = state::putHandoverNoteAway) }
        }

        if (state.accessPaused) {
            item {
                ActionNote(
                    text = stringResource(R.string.access_paused_home),
                    action = stringResource(R.string.access_resume),
                    onAction = state::resumeAccess,
                )
            }
        }

        if (startStatus is WaitingForWirelessDebugging) {
            item {
                WirelessDebuggingNote(
                    developerOptions = state.developerOptions,
                    onTurnDeveloperOptionsOn = state::turnDeveloperOptionsBackOn,
                )
            }
        }

        (startStatus as? Failed)?.let { failed ->
            item {
                StartFailureCard(
                    failed = failed,
                    developerOptions = state.developerOptions,
                    onTurnDeveloperOptionsOn = state::turnDeveloperOptionsBackOn,
                    onStart = startWithPermissions,
                )
            }
        }

        if (!state.batteryIgnored) {
            item {
                BatteryWarningCard(
                    onFix = {
                        SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context) {
                            state.batteryIgnored = SettingsHelper.isIgnoringBatteryOptimizations(context)
                        }
                    }
                )
            }
        }

        // While hiding is live a server that dies and comes back on its own is expected; this is where people look.
        // A server that root started needs no debugging connection.
        if (state.hidingActive && state.serverKind != ROOT && state.serverKind != ROOT_DROPPED) {
            item { HidingActiveNote() }
        }

        item {
            StatusCard(
                running = state.running,
                kind = state.serverKind,
                uid = state.uid,
                transport = state.transport,
                startMethodLabelRes = startMethodLabelRes(state.startMethod),
            )
        }

        item {
            ServerActionButtons(
                running = state.running,
                starting = startStatus.isUnderWay,
                onStart = {
                    startWithPermissions(StartRequest.START)
                },
                onStop = { state.stop.ask(StopMark.STOP) },
                onHarakiri = { state.stop.ask(StopMark.HARAKIRI) },
                onRestart = {
                    startWithPermissions(StartRequest.RESTART)
                },
            )
        }
        item {
            DebuggingActionButtons(on = state.switches::getValue, onClick = state::offerSwitch)
            state.pendingStopToggle?.let { (switch, losses) ->
                StopToggleDialog(
                    switch = switch,
                    losses = losses,
                    onConfirm = { state.confirmStopToggle(switch) },
                    onDismiss = { state.pendingStopToggle = null },
                )
            }
        }
        item {
            OtherStartMethods(
                running = state.running,
                startingWithoutNetwork =
                    startStatus is Starting && (state.startedWithoutNetwork || ShizukuSettings.startsOverLoopback()),
                onStartWireless = {
                    startWithPermissions(StartRequest.WIRELESS)
                },
                onStartLoopback = {
                    state.startedWithoutNetwork = true
                    startWithPermissions(StartRequest.LOOPBACK)
                },
                onStartUsb = { startWith(ShizukuSettings.StartMethod.USB) },
                onStartRoot = {
                    if (ShizukuSettings.usesRoot()) startWithPermissions(StartRequest.ROOT) else onPickRoot()
                },
                onShowAdbCommand = onShowAdbCommand,
            )
        }
        item { DeviceRows(selinuxRes = state.selinuxRes, seccompRes = state.seccompRes) }

        if (state.diagnostics.isNotEmpty()) {
            item {
                DiagnosticsCard(
                    text = state.diagnostics,
                    onCopy = { copyDiagnostics(context, diagnosticsTitle, state.diagnostics) },
                )
            }
        }
    }
}

private fun copyDiagnostics(context: Context, title: String, diagnostics: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(title, diagnostics))
    Toast.makeText(context, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
}

@Composable
private fun PermissionWarningCard(ownership: PermissionOwnership, onDismiss: () -> Unit) {
    ErrorCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text =
                stringResource(
                    if (ownership is Other) R.string.home_dialog_duplicate_app_detected_title
                    else R.string.home_dialog_reboot_required_title
                ),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text =
                if (ownership is Other) {
                    stringResource(R.string.home_permission_owned_by, ownership.packageName)
                } else {
                    stringResource(R.string.home_permission_not_registered)
                },
            style = MaterialTheme.typography.bodyMedium,
        )
        PillButtonQuiet(onClick = onDismiss) { Text(stringResource(R.string.action_dismiss)) }
    }
}

@Composable
private fun TertiaryNote(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.large,
        content = content,
    )
}

@Composable
private fun ActionNote(text: String, action: String, onAction: () -> Unit) {
    TertiaryNote {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            PillButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun HandoverNote(from: String, onDone: () -> Unit) {
    TertiaryNote {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.handover_note_title), style = MaterialTheme.typography.titleSmall)
            RemoveOldApp(from)
            ByHandList()
            PackageNameRow(stringResource(R.string.move_new_id), LocalContext.current.packageName)
            PillButton(onClick = onDone) { Text(stringResource(R.string.done)) }
        }
    }
}

@Composable
private fun HidingActiveNote() {
    TertiaryNote {
        Text(
            text = stringResource(R.string.home_hiding_active_note),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** The start goes on by itself once the user has done this. */
@Composable
private fun WirelessDebuggingNote(developerOptions: DeveloperScreens, onTurnDeveloperOptionsOn: () -> Unit) {
    val context = LocalContext.current
    if (developerOptions == THERE) {
        ActionNote(
            text = stringResource(R.string.start_waits_for_wireless_debugging),
            action = stringResource(R.string.wireless_debugging),
            onAction = {
                val _ = runCatching { SettingsPage.Developer.HighlightWirelessDebugging.launch(context) }
            },
        )
    } else {
        ActionNote(
            text =
                stringResource(
                    if (developerOptions == OFF) R.string.start_waits_for_developer_options
                    else R.string.start_failed_developer_options_off
                ),
            action = stringResource(R.string.action_turn_on_developer_options),
            onAction = onTurnDeveloperOptionsOn,
        )
    }
}

@Composable
private fun StartFailureCard(
    failed: StartStatus.Failed,
    developerOptions: DeveloperScreens,
    onTurnDeveloperOptionsOn: () -> Unit,
    onStart: (StartRequest) -> Unit,
) {
    ErrorCard {
        Text(
            // The failures that name a command to run mark it with <b>.
            text = "${stringResource(R.string.start_failed)}: " + failed.message.stripHtmlTags(),
            style = MaterialTheme.typography.bodyMedium,
        )

        // These two are answered by a screen under Developer options.
        val needsDeveloperOptions = failed.kind == SETTINGS || failed.kind == PAIRING
        val developerOptionsHidden = needsDeveloperOptions && developerOptions != THERE

        if (developerOptionsHidden) {
            Text(
                text =
                    stringResource(
                        if (developerOptions == OFF) R.string.start_failed_developer_options_missing
                        else R.string.start_failed_developer_options_off
                    ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (developerOptionsHidden) {
                ErrorActionButton(R.string.action_turn_on_developer_options, onTurnDeveloperOptionsOn)
            } else {
                StartFailureAction(failed.kind, onStart)
            }

            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { StartStatusReporter.clear() },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
            ) {
                Text(stringResource(R.string.action_dismiss))
            }
        }
    }
}

@Composable
private fun StartFailureAction(kind: StartFailureKind, onStart: (StartRequest) -> Unit) {
    val context = LocalContext.current
    when (kind) {
        WIFI ->
            ErrorActionButton(R.string.connect) {
                val _ = runCatching { context.startActivity(SettingsPage.InternetPanel.buildIntent(context)) }
            }
        PORT -> ErrorActionButton(R.string.action_open_adb_port) { onStart(OPEN_ADB_PORT) }
        SETTINGS ->
            ErrorActionButton(R.string.wireless_debugging) {
                val _ = runCatching { SettingsPage.Developer.HighlightWirelessDebugging.launch(context) }
            }
        PAIRING ->
            ErrorActionButton(R.string.action_pair) {
                val _ = runCatching { context.showAccessibilityDialog() }
            }
        // No other method starts by itself in root's place, so that nothing switches debugging on unasked.
        ROOT -> {
            ErrorActionButton(R.string.retry) { onStart(ROOT) }
            ErrorActionButton(R.string.home_wireless_adb_title) { onStart(WIRELESS) }
            if (context.canWriteSecureSettings()) {
                ErrorActionButton(R.string.home_loopback_title) { onStart(LOOPBACK) }
            }
            ErrorActionButton(R.string.home_usb_adb_title) { onStart(OPEN_ADB_PORT) }
        }
        GENERIC -> Unit
    }
}

@Composable
private fun BatteryWarningCard(onFix: () -> Unit) {
    ErrorCard {
        Text(
            text = stringResource(R.string.home_battery_warning),
            style = MaterialTheme.typography.bodyMedium,
        )

        Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            ErrorActionButton(R.string.snackbar_action_fix, onFix)
        }
    }
}

@Composable
private fun StopToggleDialog(
    switch: DebugSwitch,
    losses: List<AdbEnvironment.Loss>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val stopsShizuku = ShizukuStops in losses
    val closedPort = losses.firstNotNullOfOrNull { (it as? TcpPortCloses)?.port }
    val message =
        when {
            stopsShizuku && closedPort != null -> stringResource(R.string.debug_switch_off_stops_both, closedPort)
            closedPort != null -> stringResource(R.string.debug_switch_off_closes_port, closedPort)
            else -> stringResource(R.string.debug_switch_off_stops_shizuku)
        }
    ConfirmDialog(
        title = stringResource(R.string.debug_switch_off_title, stringResource(switch.lab.label)),
        message = switch.restorable?.takeIf { stopsShizuku }?.let { stopWarning(message, it) } ?: message,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        confirmLabel = stringResource(R.string.turn_off),
    )
}

private const val CHEVRON_OPEN_DEGREES = 180f

/** The rarely-wanted start methods, folded behind one card: the Start button already uses the one set. */
@Composable
private fun OtherStartMethods(
    running: Boolean,
    startingWithoutNetwork: Boolean,
    onStartWireless: () -> Unit,
    onStartLoopback: () -> Unit,
    onStartUsb: () -> Unit,
    onStartRoot: () -> Unit,
    onShowAdbCommand: () -> Unit,
) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ExpressiveCard(
            icon = Icons.Rounded.MoreHoriz,
            title = stringResource(R.string.home_other_methods),
            onClick = { open = !open },
            trailing = {
                val turn by
                    animateFloatAsState(
                        targetValue = if (open) CHEVRON_OPEN_DEGREES else 0f,
                        label = "otherMethodsChevron",
                    )
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.rotate(turn),
                )
            },
        )

        if (open) {
            ExpressiveCard(
                icon = Icons.Rounded.Wifi,
                title = stringResource(R.string.home_wireless_adb_title),
                body = stringResource(R.string.home_wireless_adb_summary),
                enabled = !running,
                onClick = onStartWireless,
            )
            // Loopback writes adb_wifi_enabled, so it needs WRITE_SECURE_SETTINGS.
            val canWriteSettings = context.canWriteSecureSettings()
            ExpressiveCard(
                icon = Icons.Outlined.WifiTethering,
                title = stringResource(R.string.home_loopback_title),
                body =
                    stringResource(
                        when {
                            !canWriteSettings -> R.string.settings_needs_write_secure_settings
                            startingWithoutNetwork -> R.string.home_wireless_adb_starting_without_wifi
                            else -> R.string.home_loopback_summary
                        }
                    ),
                enabled = !running && canWriteSettings,
                onClick = onStartLoopback,
            )
            ExpressiveCard(
                icon = Icons.Rounded.Usb,
                title = stringResource(R.string.home_usb_adb_title),
                body = usbStartBody(),
                enabled = !running,
                onClick = onStartUsb,
            )
            ExpressiveCard(
                icon = Icons.Rounded.Computer,
                title = stringResource(R.string.intents_adb_command),
                body = stringResource(R.string.home_adb_command_summary),
                enabled = !running,
                onClick = onShowAdbCommand,
            )
            ExpressiveCard(
                icon = Icons.Rounded.AdminPanelSettings,
                title = stringResource(R.string.root_access_title),
                body = stringResource(R.string.home_root_summary),
                enabled = !running,
                onClick = onStartRoot,
            )
        }
    }
}

/** A USB start needs the TCP port; with no network and no port, the wireless card is the other way. */
@Composable
private fun usbStartBody(): String =
    stringResource(
            if (!EnvironmentUtils.isWifiConnected() && EnvironmentUtils.getAdbTcpPort() <= 0) {
                R.string.home_usb_adb_needs_network
            } else {
                R.string.home_usb_adb_summary
            }
        )
        .stripHtmlTags()

/** Same rows KernelSU's manager shows, so the device is described the same way in both apps. */
@Composable
private fun DeviceRows(@StringRes selinuxRes: Int?, @StringRes seccompRes: Int?) {
    val rows =
        listOf(
            R.string.home_device_manager_version to BuildConfig.VERSION_NAME,
            R.string.home_device_android_version to androidVersion(),
            R.string.home_device_kernel_version to kernelVersion(),
            R.string.home_device_model to deviceModel(),
            R.string.home_device_fingerprint to (Build.FINGERPRINT ?: "-"),
            R.string.home_device_selinux to (selinuxRes?.let { stringResource(it) } ?: "-"),
            R.string.home_device_seccomp to (seccompRes?.let { stringResource(it) } ?: "-"),
        )
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        rows.forEach { (label, value) ->
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(label)) },
                    supportingContent = { Text(value) },
                )
            }
        }
    }
}

@Composable
private fun AdbCommandDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    ConfirmDialog(
        title = stringResource(R.string.intents_adb_command),
        onDismiss = onDismiss,
        onConfirm = {
            if (ClipboardUtils.put(context, Starter.adbCommand)) {
                Toast.makeText(context, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
            }
            onDismiss()
        },
        confirmLabel = stringResource(R.string.copy),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(Starter.adbCommand, fontFamily = FontFamily.Monospace)
            Text(stringResource(R.string.intents_adb_command_linked))
            Text(Starter.linkedAdbCommand, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun StatusCard(
    running: Boolean,
    kind: ServerKind,
    transport: String,
    uid: Int?,
    @StringRes startMethodLabelRes: Int,
) {
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        StatusSummaryCard(running)
        StatusFactsCard(
            kind = kind,
            uid = uid,
            transport = transport,
            startMethodLabelRes = startMethodLabelRes,
        )
    }
}

@Composable
private fun StatusSummaryCard(running: Boolean) {
    // "Stopped" is a normal state, not an error, so a neutral surface rather than a red one.
    val containerColor =
        if (running) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor =
        if (running) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    val shape = MaterialTheme.shapes.large
    val outlined = LocalAmoledTheme.current && !running

    Surface(
        modifier =
            Modifier.fillMaxWidth()
                .then(
                    if (outlined) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape) else Modifier
                ),
        color = containerColor,
        contentColor = contentColor,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // On AMOLED every surface is black, so the ring is what keeps the badge visible on the stopped card.
            Surface(
                modifier = Modifier.size(58.dp),
                shape = CircleShape,
                color = contentColor.copy(alpha = 0.12f),
                contentColor = contentColor,
                border = if (LocalAmoledTheme.current) BorderStroke(1.dp, contentColor.copy(alpha = 0.45f)) else null,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (running) Icons.Rounded.Check else Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(if (running) R.string.running else R.string.status_stopped_short),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(
                        if (running) R.string.home_status_service_active else R.string.home_status_service_stopped
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor.copy(alpha = 0.74f),
                )
            }
        }
    }
}

@Composable
private fun StatusFactsCard(
    kind: ServerKind,
    uid: Int?,
    transport: String,
    @StringRes startMethodLabelRes: Int,
) {
    val context = LocalContext.current
    val shape = MaterialTheme.shapes.large
    val borderColor =
        if (LocalAmoledTheme.current) {
            MaterialTheme.colorScheme.outlineVariant
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        }
    val none = stringResource(R.string.status_value_none)
    val facts =
        listOf(
            StatusFactEntry(
                label = R.string.current,
                value = kind.labelRes()?.let { stringResource(it) } ?: none,
            ),
            StatusFactEntry(label = R.string.default_label, value = stringResource(startMethodLabelRes)),
            StatusFactEntry(label = R.string.transport, value = transport),
            StatusFactEntry(
                label = R.string.uid,
                value = uid?.toString() ?: none,
                detail = uid?.let { uidName(context, it) },
            ),
        )

    Surface(
        modifier = Modifier.fillMaxWidth().border(1.dp, borderColor, shape),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 14.dp),
            // Top, not centre: centring would lift the uid's label (it has a detail line) above the others.
            verticalAlignment = Alignment.Top,
        ) {
            facts.forEachIndexed { index, fact ->
                if (index > 0) {
                    VerticalDivider(
                        modifier = Modifier.align(Alignment.CenterVertically).height(44.dp),
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                StatusFact(
                    fact,
                    Modifier.weight(1f).padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/** KernelSU's fallback for the device name: manufacturer, brand when it differs, model. */
private fun deviceModel(): String = buildString {
    // Manufacturers report themselves in lowercase ("samsung").
    append(Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
    if (!Build.BRAND.equals(Build.MANUFACTURER, ignoreCase = true)) {
        append(' ').append(Build.BRAND)
    }
    append(' ').append(Build.MODEL)
}

private fun kernelVersion(): String = System.getProperty("os.version").orEmpty().ifEmpty { "-" }

private fun androidVersion(): String = "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"

@StringRes
private fun readSelinuxStatus(): Int? =
    when (readSelinuxMode()) {
        ENFORCING -> R.string.selinux_enforcing
        PERMISSIVE -> R.string.selinux_permissive
        DISABLED -> R.string.disabled
        null -> null
    }

private val SeccompModes =
    mapOf("0" to R.string.disabled, "1" to R.string.seccomp_strict, "2" to R.string.seccomp_filter)

@StringRes
private fun readSeccompStatus(): Int? =
    runCatching {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("Seccomp:") }?.substringAfter(':')?.trim()
        }
        .getOrNull()
        ?.let(SeccompModes::get)

internal fun readDeviceStatus(): Pair<Int?, Int?> = readSelinuxStatus() to readSeccompStatus()

private data class StatusFactEntry(
    @param:StringRes val label: Int,
    val value: String,
    val detail: String? = null,
)

@Composable
private fun StatusFact(fact: StatusFactEntry, modifier: Modifier = Modifier) {
    val quiet = LocalContentColor.current.copy(alpha = 0.7f)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        QuietFactLine(stringResource(fact.label), quiet)
        AutoSizeText(
            text = fact.value,
            // Two lines at most, shrinking first, so four facts keep the row's shape.
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
        fact.detail?.let { QuietFactLine(it, quiet) }
    }
}

@Composable
private fun QuietFactLine(text: String, color: Color) {
    AutoSizeText(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}

/** Two lines each, broken after the first word; the label shrinks rather than wrapping a stray letter. */
@Composable
private fun DebuggingActionButtons(on: (DebugSwitch) -> Boolean, onClick: (DebugSwitch) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DebugSwitch.entries.forEach { switch ->
            DebuggingButton(
                icon = switch.icon,
                label = stringResource(switch.label),
                on = on(switch),
                onClick = { onClick(switch) },
            )
        }
    }
}

@Composable
private fun RowScope.DebuggingButton(
    icon: ImageVector,
    label: String,
    on: Boolean,
    onClick: () -> Unit,
) {
    Button(
        modifier = Modifier.weight(1f).heightIn(min = 64.dp),
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
        // Theme roles, unlike Restart's fixed blue: this is a state, which may follow the wallpaper.
        colors =
            ButtonDefaults.buttonColors(
                containerColor =
                    if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor =
                    if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        border =
            if (LocalAmoledTheme.current && !on) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        Row(
            // No fillMaxWidth: the icon and label are centred as one group.
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            AutoSizeText(
                // Broken in code rather than in the string, so a translation keeps its own words.
                text = label.replaceFirst(' ', '\n'),
                textAlign = TextAlign.Center,
                maxLines = 2,
                fillWidth = false,
            )
        }
    }
}

@Composable
private fun ButtonIconLabel(icon: ImageVector, label: String) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            textAlign = TextAlign.Center,
        )
    }
}

/** Material 3 has no blue role and the palette follows the seed, so Restart's colour is fixed. */
private val RestartBlue = Color(0xFF2563EB)

/**
 * Always all three, disabled rather than hidden so the row never shifts. Pill shape and a minimum height are explicit
 * because a wrapped translation would otherwise turn one button into a rounded rectangle.
 */
@Composable
private fun ServerActionButtons(
    running: Boolean,
    starting: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onHarakiri: () -> Unit,
    onRestart: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ServerButton(enabled = !running && !starting, onClick = onStart, colors = ButtonDefaults.buttonColors()) {
            if (starting) {
                LoadingIndicator(
                    modifier = Modifier.size(22.dp),
                    // The button is disabled while starting; this still reads against the disabled container.
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                ButtonIconLabel(icon = Icons.Rounded.PlayArrow, label = stringResource(R.string.start))
            }
        }
        // Enabled while starting too: that is when a hanging start has to be called off.
        StopButton(enabled = running || starting, onClick = onStop, onLongClick = onHarakiri)
        ServerButton(
            enabled = running,
            onClick = onRestart,
            colors = ButtonDefaults.buttonColors(containerColor = RestartBlue, contentColor = Color.White),
        ) {
            ButtonIconLabel(icon = Icons.Rounded.Refresh, label = stringResource(R.string.action_restart))
        }
    }
}

/** Looks like the others, but Material's button takes no long press, and none at all while it is disabled. */
@Composable
private fun RowScope.StopButton(enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val nothingToStop = stringResource(R.string.stop_nothing_runs)
    val colors =
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
    Surface(
        modifier =
            Modifier.weight(1f)
                .heightIn(min = 56.dp)
                .clip(CircleShape)
                .semantics { if (!enabled) stateDescription = nothingToStop }
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = stringResource(R.string.harakiri),
                    onLongClick = onLongClick,
                    onClick = { if (enabled) onClick() },
                ),
        shape = CircleShape,
        color = if (enabled) colors.containerColor else colors.disabledContainerColor,
        contentColor = if (enabled) colors.contentColor else colors.disabledContentColor,
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ButtonIconLabel(icon = Icons.Rounded.Stop, label = stringResource(R.string.stop))
            }
        }
    }
}

@Composable
private fun RowScope.ServerButton(
    enabled: Boolean,
    onClick: () -> Unit,
    colors: ButtonColors,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
        enabled = enabled,
        onClick = onClick,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = colors,
        content = content,
    )
}

/** The platform says "not there" by throwing. */
private fun readPermissionOwnership(context: Context): PermissionOwnership {
    val manager = context.packageManager
    val owner = runCatching { manager.getPermissionInfo(Manifest.permission.API_V23, 0).packageName }.getOrNull()
    return permissionOwnership(context.packageName, owner)
}
