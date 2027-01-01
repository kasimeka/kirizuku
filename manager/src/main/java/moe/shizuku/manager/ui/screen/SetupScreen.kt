package moe.shizuku.manager.ui.screen

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.HomeRepairService
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.home.isAccessibilityEnabled
import moe.shizuku.manager.home.showAccessibilityDialog
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.NOTIFICATIONS_PERMISSION
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.canWriteSecureSettings
import moe.shizuku.manager.start.chooseStartMethod
import moe.shizuku.manager.start.developerOptions
import moe.shizuku.manager.start.hasPermission
import moe.shizuku.manager.start.isPermissionPermanentlyDenied
import moe.shizuku.manager.start.isUnderWay
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.notificationsAllowed
import moe.shizuku.manager.start.openAppSettings
import moe.shizuku.manager.start.turnDeveloperOptionsOn
import moe.shizuku.manager.ui.component.ErrorActionButton
import moe.shizuku.manager.ui.component.ErrorCard
import moe.shizuku.manager.ui.component.PermissionRow
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.compatibility.DeviceCompatibility

/**
 * The first-run pages: what this is, how it will start, what it needs. Starting itself stays on the home screen, since
 * a fresh install has no pairing for a wireless start. Every page is skippable; anything left undone stays on home.
 */
@Composable
fun SetupScreen(onFinish: () -> Unit, onOpenExtensions: () -> Unit = onFinish) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val pager = rememberPagerState(pageCount = { SetupStep.entries.size })
    var pickingRoot by rememberSaveable { mutableStateOf(false) }

    val wireless = remember { ShizukuSettings.getStartMethod() != ShizukuSettings.StartMethod.USB }

    var notifications by remember { mutableStateOf(context.notificationsAllowed()) }
    var battery by remember {
        mutableStateOf(SettingsHelper.isIgnoringBatteryOptimizations(context))
    }
    var nearby by remember {
        mutableStateOf(localNetworkPermission()?.let { context.hasPermission(it) } ?: true)
    }

    fun refresh() {
        notifications = context.notificationsAllowed()
        battery = SettingsHelper.isIgnoringBatteryOptimizations(context)
        nearby = localNetworkPermission()?.let { context.hasPermission(it) } ?: true
    }

    // Remember the state, not the question, for a permission Android will not ask about twice.
    var stuck by remember { mutableStateOf(emptySet<String>()) }
    var pendingPermission by remember { mutableStateOf<String?>(null) }
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // No rationale left means the dialog will never come back, so the row points at settings.
            val permission = pendingPermission
            pendingPermission = null
            if (!granted && permission != null && context.isPermissionPermanentlyDenied(permission)) {
                stuck = stuck + permission
            }
            refresh()
        }

    fun ask(permission: String) {
        if (permission in stuck) {
            context.openAppSettings()
        } else {
            pendingPermission = permission
            permissionLauncher.launch(permission)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    BackHandler(enabled = pager.currentPage > 0) {
        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
    }

    if (pickingRoot) {
        BackHandler { pickingRoot = false }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.padding(WindowInsets.safeDrawing.asPaddingValues())) {
                RootAccessScreen(RootPick.SETUP, onBack = { pickingRoot = false })
            }
        }
        return
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().padding(WindowInsets.safeDrawing.asPaddingValues())) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.setup_step,
                            pager.currentPage + 1,
                            SetupStep.entries.size,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                PillButtonQuiet(onClick = onFinish) {
                    Text(stringResource(R.string.setup_action_skip))
                }
            }

            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
            ) { page ->
                when (SetupStep.entries[page]) {
                    SetupStep.WELCOME -> WelcomePage()
                    SetupStep.PERMISSIONS ->
                        PermissionsPage(
                            wireless = wireless,
                            notifications = notifications,
                            battery = battery,
                            nearby = nearby,
                            notificationsStuck = NOTIFICATIONS_PERMISSION in stuck,
                            nearbyStuck = localNetworkPermission() in stuck,
                            onNotifications = { ask(NOTIFICATIONS_PERMISSION) },
                            onBattery = {
                                SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context) {
                                    battery = SettingsHelper.isIgnoringBatteryOptimizations(context)
                                }
                            },
                            onNearby = {
                                localNetworkPermission()?.let { ask(it) }
                            },
                        )
                    SetupStep.LOOPBACK -> LoopbackPage(onPickRoot = { pickingRoot = true })
                    SetupStep.EXTENSIONS -> ExtensionsPage()
                }
            }

            PageDots(pager.currentPage)

            NextButton(
                last = pager.currentPage >= SetupStep.entries.size - 1,
                onNext = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                onFinish = onFinish,
                onOpenExtensions = onOpenExtensions,
            )
        }
    }
}

@Composable
private fun NextButton(
    last: Boolean,
    onNext: () -> Unit,
    onFinish: () -> Unit,
    onOpenExtensions: () -> Unit,
) {
    if (last) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton(onClick = onOpenExtensions, modifier = Modifier.fillMaxWidth()) {
                Text(text = stringResource(R.string.setup_action_explore_extensions))
            }
            PillButtonQuiet(onClick = onFinish, modifier = Modifier.fillMaxWidth()) {
                Text(text = stringResource(R.string.done))
            }
        }
    } else {
        PillButton(
            onClick = onNext,
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
        ) {
            Text(text = stringResource(R.string.continue_label))
        }
    }
}

@Composable
private fun PageDots(current: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        repeat(SetupStep.entries.size) { index ->
            val selected = index == current
            Box(
                modifier =
                    Modifier.padding(horizontal = 4.dp)
                        .height(8.dp)
                        .width(if (selected) 24.dp else 8.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                        )
            )
        }
    }
}

private enum class SetupStep {
    WELCOME,
    PERMISSIONS,
    LOOPBACK,
    EXTENSIONS,
}

@Composable
private fun ExtensionsPage() {
    SetupPage {
        SetupHero(Icons.Outlined.HomeRepairService)
        SetupTitle(stringResource(R.string.setup_extensions_title))
        SetupBody(stringResource(R.string.setup_extensions_body))
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = {
                        Icon(
                            Icons.Outlined.Widgets,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.setup_extensions_builtin_title)) },
                    supportingContent = { Text(stringResource(R.string.setup_extensions_builtin_body)) },
                )
            }
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = {
                        Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    },
                    headlineContent = { Text(stringResource(R.string.setup_extensions_uninstall_title)) },
                    supportingContent = { Text(stringResource(R.string.setup_extensions_uninstall_body)) },
                )
            }
            item {
                SegmentedListItem(
                    centerSlots = true,
                    leadingContent = {
                        Icon(Icons.Outlined.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    },
                    headlineContent = { Text(stringResource(R.string.setup_extensions_custom_title)) },
                    supportingContent = { Text(stringResource(R.string.setup_extensions_custom_body)) },
                )
            }
        }
    }
}

@Composable
private fun WelcomePage() {
    SetupPage {
        SetupHero(Icons.Rounded.AdminPanelSettings)
        SetupTitle(stringResource(R.string.setup_welcome_title))
        SetupBody(stringResource(R.string.setup_welcome_body))
    }
}

/** Starts nothing: a fresh install has no pairing, so a start here could only fail. */
@Composable
private fun PermissionsPage(
    wireless: Boolean,
    notifications: Boolean,
    battery: Boolean,
    nearby: Boolean,
    notificationsStuck: Boolean,
    nearbyStuck: Boolean,
    onNotifications: () -> Unit,
    onBattery: () -> Unit,
    onNearby: () -> Unit,
) {
    val context = LocalContext.current

    // Re-read on resume: the system screens this row sends people to are where it changes.
    var accessibilityOn by remember { mutableStateOf(context.isAccessibilityEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityOn = context.isAccessibilityEnabled()
    }

    // "Allow restricted settings" only appears in App info after the platform has refused the accessibility switch
    // once,
    // so the first tap goes to the accessibility list and the next to App info.
    var visitedAccessibility by rememberSaveable { mutableStateOf(false) }
    val sideloaded = remember { context.isSideloaded() }
    val offerRestricted = wireless && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sideloaded

    SetupPage {
        SetupTitle(stringResource(R.string.setup_permissions_title))
        SetupBody(stringResource(R.string.setup_permissions_body))

        PermissionRow(
            icon = Icons.Rounded.Notifications,
            headline = stringResource(R.string.permissions_notifications),
            reason = stringResource(R.string.permissions_notifications_summary),
            granted = notifications,
            actionLabel = stringResource(if (notificationsStuck) R.string.settings else R.string.allow),
            onAction = onNotifications,
        )

        PermissionRow(
            icon = Icons.Rounded.BatterySaver,
            headline = stringResource(R.string.battery_optimization),
            reason = stringResource(R.string.permissions_battery_summary),
            granted = battery,
            actionLabel = stringResource(R.string.allow),
            onAction = onBattery,
        )

        // Android 16 discovery finds the wireless debugging port only through this permission.
        if (wireless && localNetworkPermission() != null) {
            PermissionRow(
                icon = Icons.Rounded.Wifi,
                headline = stringResource(R.string.permissions_nearby),
                reason = stringResource(R.string.permissions_nearby_summary),
                granted = nearby,
                actionLabel = stringResource(if (nearbyStuck) R.string.settings else R.string.allow),
                onAction = onNearby,
            )
        }

        // A sideloaded app's accessibility switch is greyed out on Android 13+ until restricted settings are allowed.
        if (offerRestricted) {
            PermissionRow(
                icon = Icons.Rounded.AdminPanelSettings,
                headline = stringResource(R.string.permissions_pairing_service),
                reason =
                    stringResource(
                        if (visitedAccessibility && !accessibilityOn) {
                            R.string.permissions_pairing_service_restricted
                        } else {
                            R.string.permissions_pairing_service_reason
                        }
                    ),
                granted = accessibilityOn,
                actionLabel = stringResource(if (visitedAccessibility) R.string.settings else R.string.allow),
                onAction = {
                    if (visitedAccessibility) {
                        SettingsPage.ApplicationDetails.launch(context)
                    } else {
                        visitedAccessibility = true
                        SettingsPage.Accessibility.launch(context)
                    }
                },
            )
        }
    }
}

/** What Android left to the user, before the start goes on by itself. */
@Composable
private fun SwitchForTheUser() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf(developerOptions()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { options = developerOptions() }
    if (options == THERE) {
        SetupBody(stringResource(R.string.start_waits_for_wireless_debugging))
        PillButton(
            onClick = {
                val _ = runCatching { SettingsPage.Developer.HighlightWirelessDebugging.launch(context) }
            }
        ) {
            Text(stringResource(R.string.wireless_debugging))
        }
    } else {
        SetupBody(stringResource(R.string.start_waits_for_developer_options))
        PillButton(
            onClick = {
                scope.launch {
                    turnDeveloperOptionsOn(context)
                    options = developerOptions()
                }
            }
        ) {
            Text(stringResource(R.string.action_turn_on_developer_options))
        }
    }
}

@Composable
private fun LoopbackPage(onPickRoot: () -> Unit) {
    val context = LocalContext.current
    var running by remember { mutableStateOf(ShizukuStateMachine.isRunning()) }
    var usingLoopback by remember { mutableStateOf(ShizukuSettings.startsOverLoopback()) }
    var usingRoot by remember { mutableStateOf(ShizukuSettings.getStartMethod() == ShizukuSettings.StartMethod.ROOT) }
    var wirelessOn by remember { mutableStateOf(EnvironmentUtils.wirelessDebuggingState().mayBeOn) }
    var canWriteSecure by remember { mutableStateOf(context.canWriteSecureSettings()) }
    val miui = remember { runCatching { DeviceCompatibility.isMiui() }.getOrDefault(false) }
    val startStatus by StartStatusReporter.status.collectAsState()
    val starting = startStatus.isUnderWay

    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = {
            running = ShizukuStateMachine.isRunning()
        }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ShizukuStateMachine.update()
        running = ShizukuStateMachine.isRunning()
        usingLoopback = ShizukuSettings.startsOverLoopback()
        usingRoot = ShizukuSettings.getStartMethod() == ShizukuSettings.StartMethod.ROOT
        wirelessOn = EnvironmentUtils.wirelessDebuggingState().mayBeOn
        canWriteSecure = context.canWriteSecureSettings()
    }

    SetupPage {
        SetupHero(Icons.Rounded.Wifi)
        SetupTitle(stringResource(R.string.setup_loopback_title))
        SetupBody(stringResource(R.string.setup_loopback_body))
        if (miui) {
            ErrorCard {
                Text(
                    text = stringResource(R.string.setup_loopback_miui_data).stripHtmlTags(),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    ErrorActionButton(R.string.app_info) { context.openAppSettings() }
                }
            }
        }

        val start = SetupStart.of(startStatus, running)
        when {
            start == WAITS_FOR_USER -> {
                SwitchForTheUser()
            }
            start == UNDER_WAY -> SetupBody(stringResource(R.string.wadb_notification_title))
            start == NO_SERVER -> {
                SetupBody(stringResource(R.string.setup_loopback_needs_server))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (wirelessOn || canWriteSecure) {
                        PillButton(
                            onClick = {
                                ShizukuReceiverStarter.start(
                                    context,
                                    userInitiated = true,
                                    startMethod = ShizukuSettings.StartMethod.WIRELESS,
                                    trigger = SETUP_WIRELESS,
                                )
                            },
                            enabled = !starting,
                        ) {
                            Text(stringResource(R.string.setup_loopback_start_wireless))
                        }
                        PillButtonQuiet(
                            onClick = {
                                val _ = runCatching { context.showAccessibilityDialog() }
                            }
                        ) {
                            Text(stringResource(R.string.action_pair))
                        }
                    } else {
                        PillButton(
                            onClick = {
                                val _ = runCatching { context.showAccessibilityDialog() }
                            }
                        ) {
                            Text(stringResource(R.string.action_pair))
                        }
                        PillButtonQuiet(
                            onClick = {
                                val _ = runCatching {
                                    SettingsPage.Developer.HighlightWirelessDebugging.launch(context)
                                }
                            }
                        ) {
                            Text(stringResource(R.string.wireless_debugging))
                        }
                    }
                }
            }
            usingLoopback || usingRoot -> {
                Text(
                    text = stringResource(if (usingRoot) R.string.setup_root_done else R.string.setup_loopback_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            else -> {
                SetupBody(stringResource(R.string.setup_loopback_ready))
                PillButton(
                    onClick = {
                        chooseStartMethod(ShizukuSettings.StartMethod.LOOPBACK)
                        usingLoopback = true
                        ShizukuReceiverStarter.start(
                            context,
                            forceStart = true,
                            userInitiated = true,
                            startMethod = ShizukuSettings.StartMethod.LOOPBACK,
                            trigger = SETUP_LOOPBACK,
                        )
                    },
                    enabled = !starting,
                ) {
                    Text(stringResource(R.string.setup_loopback_title))
                }
            }
        }

        // Also beside a start that waits, such as for Wi-Fi: this one takes its place.
        if (!(usingRoot && (starting || running))) {
            PillButtonQuiet(onClick = onPickRoot) { Text(stringResource(R.string.setup_use_root)) }
        }

        val failed = startStatus as? Failed
        if (failed != null) {
            Text(
                text = failed.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            when (failed.kind) {
                SETTINGS ->
                    PillButtonQuiet(
                        onClick = {
                            val _ = runCatching { SettingsPage.Developer.HighlightWirelessDebugging.launch(context) }
                        }
                    ) {
                        Text(stringResource(R.string.wireless_debugging))
                    }
                WIFI ->
                    PillButtonQuiet(
                        onClick = {
                            val _ = runCatching {
                                context.startActivity(SettingsPage.InternetPanel.buildIntent(context))
                            }
                        }
                    ) {
                        Text(stringResource(R.string.connect))
                    }
                PAIRING ->
                    PillButtonQuiet(
                        onClick = {
                            val _ = runCatching { context.showAccessibilityDialog() }
                        }
                    ) {
                        Text(stringResource(R.string.action_pair))
                    }
                PORT,
                ROOT,
                GENERIC -> Unit
            }
        }
    }
}

/** Android's restricted settings block a sideloaded app's accessibility switch until the user allows it by hand. */
private fun Context.isSideloaded(): Boolean {
    val installer = runCatching { packageManager.getInstallSourceInfo(packageName).installingPackageName }.getOrNull()
    return installer != "com.android.vending"
}

@Composable
private fun SetupPage(content: @Composable () -> Unit) {
    Column(
        modifier =
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        content()
    }
}

@Composable
private fun SetupHero(icon: ImageVector) {
    Box(
        modifier =
            Modifier.size(72.dp)
                .clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp),
        )
    }
}

@Composable
private fun SetupTitle(text: String) {
    Text(text = text, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun SetupBody(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
