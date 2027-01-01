package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Coffee
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.materialkolor.PaletteStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.move.MoveActivity
import moe.shizuku.manager.move.newApp
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.settings.AppBackup
import moe.shizuku.manager.settings.BugReportDialogActivity
import moe.shizuku.manager.settings.message
import moe.shizuku.manager.start.AdbEnvironment
import moe.shizuku.manager.start.AdbPortPersistence
import moe.shizuku.manager.start.askedAdbEnvironment
import moe.shizuku.manager.start.assumedAdbEnvironment
import moe.shizuku.manager.start.canWriteSecureSettings
import moe.shizuku.manager.start.changeAdbWithoutDeveloperOptions
import moe.shizuku.manager.start.chooseStartMethod
import moe.shizuku.manager.start.startMethodLabelRes
import moe.shizuku.manager.start.tcpModeRuleFor
import moe.shizuku.manager.start.turnOffTcpMode
import moe.shizuku.manager.start.turnOnTcpMode
import moe.shizuku.manager.storage.ReadBackup
import moe.shizuku.manager.storage.ReadOutcome
import moe.shizuku.manager.ui.Detail
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.ChoiceRow
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SectionHeader
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedColumnScope
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.UpdateDialog
import moe.shizuku.manager.ui.component.stopWarning
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.ui.component.watchWindowHeight
import moe.shizuku.manager.ui.televisionReturnFocus
import moe.shizuku.manager.ui.theme.DEFAULT_ACCENT_COLOR
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.ui.theme.ThemeState
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.beyondScreens
import moe.shizuku.manager.utils.findActivity
import moe.shizuku.manager.utils.readSelinuxMode
import moe.shizuku.manager.worker.UpdateCheckWorker

/** The value the accent dialog uses to open the free-form HEX entry. */
private const val CUSTOM_ACCENT = "custom"

private val AccentChoices =
    listOf(
        DEFAULT_ACCENT_COLOR to R.string.settings_accent_indigo,
        "#6750A4" to R.string.settings_accent_purple,
        "#1565C0" to R.string.settings_accent_blue,
        "#006A6A" to R.string.settings_accent_teal,
        "#2E6B30" to R.string.settings_accent_green,
        "#8B5000" to R.string.settings_accent_orange,
        "#8E4585" to R.string.settings_accent_pink,
    )

private const val ACCENT_DIGITS = 6

private const val PORT_DIGITS = 5

private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/** A six-digit HEX colour in the form the theme stores, or null when it is not one. */
internal fun normalizedAccentHex(value: String): String? {
    val digits = value.trim().removePrefix("#")
    if (digits.length != ACCENT_DIGITS || !digits.all { it.isHexDigit() }) return null
    return "#${digits.uppercase()}"
}

private val PaletteStyles =
    listOf(
        PaletteStyle.TonalSpot,
        PaletteStyle.Vibrant,
        PaletteStyle.Expressive,
        PaletteStyle.Monochrome,
    )

@StringRes
private fun paletteLabelRes(style: PaletteStyle): Int =
    when (style) {
        PaletteStyle.Vibrant -> R.string.settings_palette_vibrant
        PaletteStyle.Expressive -> R.string.settings_palette_expressive
        PaletteStyle.Monochrome -> R.string.settings_palette_monochrome
        else -> R.string.settings_palette_tonal_spot
    }

private enum class SettingsSection(
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    val icon: ImageVector,
) {
    STARTUP(
        R.string.settings_section_startup,
        R.string.settings_section_startup_summary,
        Icons.Outlined.PowerSettingsNew,
    ),
    WIRELESS(
        R.string.wireless_debugging,
        R.string.settings_section_wireless_summary,
        Icons.Outlined.Wifi,
    ),
    HIDING(
        R.string.hiding,
        R.string.settings_section_hiding_summary,
        Icons.Outlined.VisibilityOff,
    ),
    USERS(
        R.string.settings_section_users,
        R.string.settings_section_users_summary,
        Icons.Outlined.Devices,
    ),
    TOOLS(
        R.string.settings_section_tools,
        R.string.settings_section_tools_summary,
        Icons.Outlined.Tune,
    ),
    APPEARANCE(
        R.string.settings_section_appearance,
        R.string.settings_section_appearance_summary,
        Icons.Outlined.Palette,
    ),
}

private sealed interface SettingsDialog {
    /** Applying [action] needs the server restarted; [wifiNote] adds that the restart needs Wi-Fi. */
    class Restart(val wifiNote: Boolean, val action: () -> Unit) : SettingsDialog

    data object CloseTcpInUse : SettingsDialog

    data object CloseTcpRequired : SettingsDialog

    data object LoopbackNeedsTcpMode : SettingsDialog

    data object HideDeveloperOptions : SettingsDialog

    class Battery(val action: () -> Unit) : SettingsDialog

    class Restore(val backup: ReadBackup) : SettingsDialog

    data object Theme : SettingsDialog

    data object Accent : SettingsDialog

    data object CustomAccent : SettingsDialog

    data object Palette : SettingsDialog

    data object TcpPort : SettingsDialog

    data object StartMethod : SettingsDialog
}

/** Coroutines go through [scope], the screen's, so a write is not cancelled when its category or dialog closes. */
private class SettingsState(private val context: Context, val scope: CoroutineScope) {
    var dialog by mutableStateOf<SettingsDialog?>(null)

    var startOnBoot by mutableStateOf(ShizukuSettings.getStartOnBoot())
    var watchdog by mutableStateOf(ShizukuSettings.getWatchdog())
    var autoDisableUsb by mutableStateOf(ShizukuSettings.getAutoDisableUsbDebugging())
    var autoDisableUsbAfterStart by mutableStateOf(ShizukuSettings.getAutoDisableUsbDebuggingAfterStart())
    var autoDisableWireless by mutableStateOf(ShizukuSettings.getAutoDisableWirelessDebugging())
    var autoDisableWirelessAfterStart by mutableStateOf(ShizukuSettings.getAutoDisableWirelessDebuggingAfterStart())
    var startMethod by mutableStateOf(ShizukuSettings.getStartMethod())
    var rootDrop by mutableStateOf(ShizukuSettings.getRootDrop())
    var waitForWifi by mutableStateOf(ShizukuSettings.getWaitForWifi())
    val overLoopback
        get() = startMethod == LOOPBACK

    var persistAdbPort by mutableStateOf(ShizukuSettings.getPersistAdbPort())
    var tcpMode by mutableStateOf(ShizukuSettings.getTcpMode())
    var tcpPort by mutableStateOf(ShizukuSettings.getTcpPort().toString())
    var checkForUpdates by mutableStateOf(ShizukuSettings.isCheckForUpdatesEnabled())
    /** The newer release a manual check found, shown with its changes until it is installed or put off. */
    var updateOffer by mutableStateOf<UpdateHelper.Release?>(null)
    var nightMode by mutableIntStateOf(ShizukuSettings.getNightMode())
    var useSystemColor by mutableStateOf(booleanPreference(ShizukuSettings.Keys.KEY_USE_SYSTEM_COLOR, true))
    var blackNight by mutableStateOf(booleanPreference(ShizukuSettings.Keys.KEY_BLACK_NIGHT_THEME, false))
    var blackNightBackgroundOnly by
        mutableStateOf(booleanPreference(ShizukuSettings.Keys.KEY_AMOLED_BACKGROUND_ONLY, false))
    var highContrast by mutableStateOf(booleanPreference(ShizukuSettings.Keys.KEY_HIGH_CONTRAST, false))
    var showScrollToTop by mutableStateOf(ShizukuSettings.getShowScrollToTop())
    var accentColor by
        mutableStateOf(
            normalizedAccentHex(
                ShizukuSettings.getPreferences().getString(ShizukuSettings.Keys.KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR)
                    ?: DEFAULT_ACCENT_COLOR
            ) ?: DEFAULT_ACCENT_COLOR
        )
    var paletteStyle by
        mutableStateOf(
            runCatching {
                    PaletteStyle.valueOf(
                        ShizukuSettings.getPreferences()
                            .getString(ShizukuSettings.Keys.KEY_PALETTE_STYLE, PaletteStyle.TonalSpot.name)
                            ?: PaletteStyle.TonalSpot.name
                    )
                }
                .getOrDefault(PaletteStyle.TonalSpot)
        )

    var legacyPairing by mutableStateOf(ShizukuSettings.getLegacyPairing())
    var secureQuickTiles by mutableStateOf(ShizukuSettings.getSecureQuickTiles())
    var requireGrantAuthentication by mutableStateOf(ShizukuSettings.getRequireGrantAuthentication())
    var adbWithoutDeveloperOptions by mutableStateOf(ShizukuSettings.getAdbWithoutDeveloperOptions())
    var adbWithoutDeveloperOptionsAfterStart by
        mutableStateOf(ShizukuSettings.getAdbWithoutDeveloperOptionsAfterStart())

    // Granted behind this screen's back (a running server grants it, so does `pm grant`), so re-read on resume.
    var writeSecureSettings by mutableStateOf(context.canWriteSecureSettings())

    private var liveEnvironment by mutableStateOf(context.assumedAdbEnvironment())
    private val reading = Mutex()

    fun readLive() {
        scope.launch {
            // One after another, so that the last answer is the latest.
            reading.withLock { liveEnvironment = withContext(Dispatchers.IO) { context.askedAdbEnvironment() } }
        }
    }

    fun cutsRunningServer(off: AdbEnvironment.Event): Boolean = ShizukuStops in liveEnvironment.lossesFrom(off)

    private fun tcpModeNeedsRestart(enabled: Boolean): Boolean = (EnvironmentUtils.getAdbTcpPort() > 0) != enabled

    fun changeTcpMode(checked: Boolean) {
        when {
            !checked && tcpModeRuleFor(startMethod) == REQUIRED -> dialog = CloseTcpRequired

            !checked && EnvironmentUtils.getAdbTcpPort() > 0 -> {
                if (cutsRunningServer(TcpPortClosed)) {
                    dialog = CloseTcpInUse
                } else {
                    scope.launch {
                        val port = EnvironmentUtils.getAdbTcpPort()
                        if (port > 0) AdbStarter.stopTcp(port)
                        turnOffTcpMode()
                    }
                }
            }

            ShizukuStateMachine.isRunning() && tcpModeNeedsRestart(checked) ->
                dialog =
                    SettingsDialog.Restart(wifiNote = true) {
                        if (checked) turnOnTcpMode() else turnOffTcpMode()
                    }

            else -> {
                if (checked) turnOnTcpMode() else turnOffTcpMode()
            }
        }
    }

    fun applyAccentColor(value: String) {
        ShizukuSettings.getPreferences().edit { putString(ShizukuSettings.Keys.KEY_ACCENT_COLOR, value) }
        accentColor = value
        ThemeState.refresh()
    }

    fun applyPaletteStyle(value: PaletteStyle) {
        ShizukuSettings.getPreferences().edit { putString(ShizukuSettings.Keys.KEY_PALETTE_STYLE, value.name) }
        paletteStyle = value
        ThemeState.refresh()
    }

    /** A refused write (no WRITE_SECURE_SETTINGS, perhaps lost to a reinstall) leaves the setting as the device is. */
    fun changeAdbWithoutDeveloperOptions(enable: Boolean) {
        scope.launch {
            changeAdbWithoutDeveloperOptions(context, enable)
            adbWithoutDeveloperOptions = ShizukuSettings.getAdbWithoutDeveloperOptions()
        }
    }

    fun writeBoolean(key: String, value: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(key, value) }
    }
}

internal fun booleanPreference(key: String, default: Boolean): Boolean =
    ShizukuSettings.getPreferences().getBoolean(key, default)

@Composable
fun SettingsScreen(
    bottomPadding: Dp,
    onOpenDetail: (Detail) -> Unit,
    onPickRoot: () -> Unit,
    onRunSetup: () -> Unit,
    showNavigationBarSetting: Boolean = false,
    alwaysShowNavigationBar: Boolean = false,
    onAlwaysShowNavigationBarChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val state = remember { SettingsState(context, scope) }

    // Null is the index.
    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }

    val selinuxPermissive by
        produceState(initialValue = false) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching { readSelinuxMode() }
                        .getOrNull()
                        .let {
                            it == PERMISSIVE || it == DISABLED
                        }
                }
        }
    // Switching to a method that starts without Wi-Fi while the server runs must not wait for the next start to
    // persist the port. Goes through the server, so only while it runs.
    LaunchedEffect(state.startMethod, state.tcpMode) {
        if (!ShizukuStateMachine.isRunning()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching { AdbPortPersistence.reconcile(context.applicationContext, state.startMethod) }
        }
        state.persistAdbPort = ShizukuSettings.getPersistAdbPort()
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(AppBackup.MIME_TYPE)) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val saved = withContext(Dispatchers.IO) { AppBackup.export(context, uri) }
                Toast.makeText(
                        context,
                        if (saved) R.string.settings_backup_exported else R.string.settings_backup_export_failed,
                        Toast.LENGTH_LONG,
                    )
                    .show()
            }
        }

    val restoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                when (val read = withContext(Dispatchers.IO) { AppBackup.read(context, uri) }) {
                    is ReadOutcome.Ok -> state.dialog = SettingsDialog.Restore(read.backup)
                    is ReadOutcome.Refused -> Toast.makeText(context, read.why.message(), Toast.LENGTH_LONG).show()
                }
            }
        }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            CoreSwitch.platformSettingChanges(context).collect { state.readLive() }
        }
    }
    // A start, the setup screen, tiles and automation write these behind this screen, which stays alive across tabs.
    DisposableEffect(Unit) {
        val preferences = ShizukuSettings.getPreferences()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                ShizukuSettings.Keys.KEY_TCP_MODE -> state.tcpMode = ShizukuSettings.getTcpMode()
                ShizukuSettings.Keys.KEY_START_METHOD -> {
                    state.startMethod = ShizukuSettings.getStartMethod()
                    state.autoDisableUsbAfterStart = ShizukuSettings.getAutoDisableUsbDebuggingAfterStart()
                }
                ShizukuSettings.Keys.KEY_WATCHDOG -> state.watchdog = ShizukuSettings.getWatchdog()
                ShizukuSettings.Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS ->
                    state.adbWithoutDeveloperOptions = ShizukuSettings.getAdbWithoutDeveloperOptions()
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = { state.readLive() }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        state.writeSecureSettings = context.canWriteSecureSettings()
        state.readLive()
    }

    val currentSection = section

    BackHandler(enabled = currentSection != null) { section = null }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            BarTitle.Text(stringResource(currentSection?.titleRes ?: R.string.settings)),
            navigation = currentSection?.let { BarNavigation.Back { section = null } },
        )

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            listModifier = Modifier,
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = bottomPadding),
            spacing = 13.dp,
        ) {
            when (currentSection) {
                null -> {
                    item { SectionIndex(onOpen = { section = it }) }
                    item { AboutSection(state) }
                }
                STARTUP -> item { StartupSection(state) }
                WIRELESS -> item { WirelessSection(state, selinuxPermissive) }
                HIDING -> item { HidingSection(onOpenDetail) }
                USERS -> item { UsersSection() }
                TOOLS -> {
                    item { ToolsSection(state, onOpenDetail, onRunSetup) }
                    item {
                        SectionHeader(
                            stringResource(R.string.settings_backup_section),
                            Modifier.padding(top = 12.dp),
                        )
                    }
                    item {
                        BackupSection(
                            onExport = { exportLauncher.launch(AppBackup.fileName()) },
                            onRestore = {
                                restoreLauncher.launch(
                                    arrayOf(
                                        AppBackup.MIME_TYPE,
                                        "application/json",
                                        "text/plain",
                                        "application/octet-stream",
                                    )
                                )
                            },
                        )
                    }
                }
                APPEARANCE ->
                    item {
                        AppearanceSection(
                            state,
                            showNavigationBarSetting,
                            alwaysShowNavigationBar,
                            onAlwaysShowNavigationBarChange,
                        )
                    }
            }
        }
    }

    SettingsDialogs(state, onPickRoot)
}

/** A row with a switch; the whole row toggles it. */
@Composable
private fun SegmentedColumnScope.SwitchItem(
    icon: ImageVector,
    @StringRes title: Int,
    summary: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    item {
        SegmentedListItem(
            centerSlots = true,
            leadingContent = { SettingsIcon(icon) },
            headlineContent = { Text(stringResource(title)) },
            supportingContent = if (summary == null) null else ({ Text(summary) }),
            switchState = checked,
            switchEnabled = enabled,
            onSwitchChange = onChange,
        )
    }
}

/** A row that opens something, marked with a chevron. */
@Composable
private fun SegmentedColumnScope.LinkItem(
    icon: ImageVector,
    @StringRes title: Int,
    summary: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    item {
        SegmentedListItem(
            modifier = modifier,
            centerSlots = true,
            leadingContent = { SettingsIcon(icon) },
            headlineContent = { Text(stringResource(title)) },
            supportingContent = if (summary == null) null else ({ Text(summary) }),
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
            onClick = onClick,
        )
    }
}

@Composable
private fun SectionIndex(onOpen: (SettingsSection) -> Unit) {
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        SettingsSection.entries.forEach { target ->
            LinkItem(target.icon, target.titleRes, stringResource(target.summaryRes)) { onOpen(target) }
        }
    }
}

@Composable
private fun StartupSection(state: SettingsState) {
    with(state) {
        val context = LocalContext.current
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            SwitchItem(Icons.Outlined.PowerSettingsNew, R.string.start_on_boot, null, startOnBoot) { checked ->
                if (checked && needsBatteryPrompt(context)) {
                    dialog = SettingsDialog.Battery {
                        ShizukuSettings.setStartOnBoot(context, true)
                        startOnBoot = ShizukuSettings.getStartOnBoot()
                    }
                    startOnBoot = false
                } else {
                    ShizukuSettings.setStartOnBoot(context, checked)
                    startOnBoot = ShizukuSettings.getStartOnBoot()
                }
            }
            SwitchItem(
                Icons.Outlined.MonitorHeart,
                R.string.watchdog,
                stringResource(R.string.settings_watchdog_summary),
                watchdog,
            ) { checked ->
                if (checked && needsBatteryPrompt(context)) {
                    dialog = SettingsDialog.Battery {
                        ShizukuSettings.setWatchdog(context, true)
                        watchdog = true
                    }
                } else {
                    ShizukuSettings.setWatchdog(context, checked)
                    watchdog = checked
                }
            }
            LinkItem(
                Icons.Outlined.RocketLaunch,
                R.string.settings_start_method,
                stringResource(startMethodLabelRes(startMethod)),
            ) {
                dialog = StartMethod
            }
            if (startMethod == ROOT || ShizukuSettings.getRootWorked()) {
                SwitchItem(
                    Icons.Outlined.Shield,
                    R.string.root_drop,
                    stringResource(R.string.root_drop_summary),
                    rootDrop,
                ) {
                    ShizukuSettings.setRootDrop(it)
                    rootDrop = it
                }
            }
            UsbDebuggingRows(state)
            WirelessDebuggingRows(state)
            DeveloperOptionsRows(state)
            SwitchItem(
                Icons.Outlined.NetworkCheck,
                R.string.settings_wait_for_wifi,
                stringResource(R.string.settings_wait_for_wifi_summary),
                waitForWifi,
            ) {
                ShizukuSettings.setWaitForWifi(it)
                waitForWifi = it
            }
        }
    }
}

/**
 * Switches whose whole effect is one secure-settings write, so offered only while that write can be made. On stays
 * operable, so a device already in the state can leave it.
 */
@Composable
private fun SegmentedColumnScope.UsbDebuggingRows(state: SettingsState) {
    with(state) {
        SwitchItem(
            Icons.Outlined.Usb,
            R.string.settings_auto_disable_usb_debugging,
            stringResource(
                if (writeSecureSettings) R.string.settings_auto_disable_usb_debugging_summary
                else R.string.settings_needs_write_secure_settings
            ),
            autoDisableUsb,
            enabled = autoDisableUsb || writeSecureSettings,
        ) {
            writeBoolean(ShizukuSettings.Keys.KEY_AUTO_DISABLE_USB_DEBUGGING, it)
            autoDisableUsb = it
        }
        if (autoDisableUsb) {
            val cuts = cutsRunningServer(AdbEnvironment.Event.UsbDebugging(on = false))
            SwitchItem(
                Icons.Outlined.Restore,
                R.string.settings_after_start,
                stringResource(
                    if (cuts) R.string.settings_after_start_cuts_usb
                    else R.string.settings_auto_disable_usb_after_start_summary
                ),
                autoDisableUsbAfterStart,
                enabled = autoDisableUsbAfterStart || !cuts,
            ) {
                writeBoolean(ShizukuSettings.Keys.KEY_AUTO_DISABLE_USB_DEBUGGING_AFTER_START, it)
                autoDisableUsbAfterStart = it
            }
        }
    }
}

@Composable
private fun SegmentedColumnScope.WirelessDebuggingRows(state: SettingsState) {
    with(state) {
        SwitchItem(
            Icons.Outlined.Wifi,
            R.string.settings_auto_disable_wireless_debugging,
            stringResource(
                if (writeSecureSettings) R.string.settings_auto_disable_wireless_debugging_summary
                else R.string.settings_needs_write_secure_settings
            ),
            autoDisableWireless,
            enabled = autoDisableWireless || writeSecureSettings,
        ) {
            writeBoolean(ShizukuSettings.Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING, it)
            autoDisableWireless = it
        }
        if (autoDisableWireless) {
            val cuts = cutsRunningServer(AdbEnvironment.Event.WirelessDebugging(on = false))
            SwitchItem(
                Icons.Outlined.Restore,
                R.string.settings_after_start,
                stringResource(
                    if (cuts) R.string.settings_after_start_cuts_wireless
                    else R.string.settings_auto_disable_wireless_after_start_summary
                ),
                autoDisableWirelessAfterStart,
                enabled = autoDisableWirelessAfterStart || !cuts,
            ) {
                writeBoolean(ShizukuSettings.Keys.KEY_AUTO_DISABLE_WIRELESS_DEBUGGING_AFTER_START, it)
                autoDisableWirelessAfterStart = it
            }
        }
    }
}

@Composable
private fun SegmentedColumnScope.DeveloperOptionsRows(state: SettingsState) {
    with(state) {
        SwitchItem(
            Icons.Outlined.DeveloperMode,
            R.string.settings_adb_without_developer_options,
            stringResource(
                if (writeSecureSettings) R.string.settings_adb_without_developer_options_summary
                else R.string.settings_needs_write_secure_settings
            ),
            adbWithoutDeveloperOptions,
            enabled = adbWithoutDeveloperOptions || writeSecureSettings,
        ) { checked ->
            // Hiding Developer options asks first; putting them back is the safe direction.
            if (checked) {
                dialog = HideDeveloperOptions
            } else {
                changeAdbWithoutDeveloperOptions(false)
            }
        }
        if (adbWithoutDeveloperOptions) {
            SwitchItem(
                Icons.Outlined.Restore,
                R.string.settings_after_start,
                stringResource(R.string.settings_adb_without_developer_options_after_start_summary),
                adbWithoutDeveloperOptionsAfterStart,
            ) {
                writeBoolean(ShizukuSettings.Keys.KEY_ADB_WITHOUT_DEVELOPER_OPTIONS_AFTER_START, it)
                adbWithoutDeveloperOptionsAfterStart = it
            }
        }
    }
}

@Composable
private fun WirelessSection(state: SettingsState, selinuxPermissive: Boolean) {
    with(state) {
        val context = LocalContext.current
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            SwitchItem(
                Icons.Outlined.Link,
                R.string.settings_tcp_mode,
                stringResource(R.string.settings_tcp_mode_summary),
                tcpMode,
                onChange = ::changeTcpMode,
            )
            if (persistAdbPort || selinuxPermissive)
                SwitchItem(
                    Icons.Outlined.PushPin,
                    R.string.settings_persist_adb_port,
                    stringResource(R.string.settings_persist_adb_port_summary),
                    persistAdbPort,
                ) { checked ->
                    // The platform may refuse, so the switch follows what happened rather than what was asked.
                    scope.launch {
                        val outcome = AdbPortPersistence.setByUser(checked)
                        persistAdbPort = ShizukuSettings.getPersistAdbPort()
                        val message =
                            when (outcome) {
                                APPLIED -> if (checked) R.string.settings_persist_adb_port_ok else null

                                REFUSED -> R.string.settings_persist_adb_port_refused

                                UNKNOWN,
                                UNAVAILABLE -> R.string.settings_persist_adb_port_unavailable
                            }
                        if (message != null) {
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            LinkItem(Icons.Outlined.Numbers, R.string.tcp_port, tcpPort) { dialog = TcpPort }
            SwitchItem(
                Icons.Outlined.Devices,
                R.string.settings_legacy_pairing,
                stringResource(R.string.settings_legacy_pairing_summary),
                legacyPairing,
            ) {
                writeBoolean(ShizukuSettings.Keys.KEY_LEGACY_PAIRING, it)
                legacyPairing = it
            }
        }
    }
}

@Composable
private fun ToolsSection(state: SettingsState, onOpenDetail: (Detail) -> Unit, onRunSetup: () -> Unit) {
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        SwitchItem(
            Icons.Outlined.Lock,
            R.string.settings_secure_quick_tiles,
            stringResource(R.string.settings_secure_quick_tiles_summary),
            state.secureQuickTiles,
        ) {
            ShizukuSettings.setSecureQuickTiles(it)
            state.secureQuickTiles = it
        }
        SwitchItem(
            Icons.Outlined.Lock,
            R.string.settings_require_grant_authentication,
            stringResource(R.string.settings_require_grant_authentication_summary),
            state.requireGrantAuthentication,
        ) {
            ShizukuSettings.setRequireGrantAuthentication(it)
            state.requireGrantAuthentication = it
        }
        DetailItem(
            HEALTH_CHECK,
            Icons.Outlined.VerifiedUser,
            R.string.settings_health_check,
            R.string.settings_health_check_summary,
            onOpenDetail,
        )
        LinkItem(
            Icons.Outlined.Tune,
            R.string.settings_run_setup,
            stringResource(R.string.settings_run_setup_summary),
            onClick = onRunSetup,
        )
        DetailItem(
            STEALTH,
            Icons.Outlined.VisibilityOff,
            R.string.tools_stealth,
            R.string.stealth_description,
            onOpenDetail,
        )
        DetailItem(
            TERMINAL,
            Icons.Outlined.Terminal,
            R.string.tools_terminal,
            R.string.tools_terminal_summary,
            onOpenDetail,
        )
        DetailItem(
            INTENTS,
            Icons.Outlined.Bolt,
            R.string.intents_title,
            R.string.intents_description,
            onOpenDetail,
        )
    }
}

@Composable
private fun SegmentedColumnScope.DetailItem(
    detail: Detail,
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes summary: Int,
    onOpenDetail: (Detail) -> Unit,
) {
    LinkItem(icon, title, stringResource(summary), Modifier.televisionReturnFocus(detail)) { onOpenDetail(detail) }
}

@Composable
private fun BackupSection(onExport: () -> Unit, onRestore: () -> Unit) {
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        LinkItem(
            Icons.Outlined.SaveAlt,
            R.string.settings_backup_export,
            stringResource(R.string.settings_backup_export_summary),
            onClick = onExport,
        )
        LinkItem(
            Icons.Outlined.Restore,
            R.string.restore,
            stringResource(R.string.settings_backup_restore_summary),
            onClick = onRestore,
        )
    }
}

@Composable
private fun AppearanceSection(
    state: SettingsState,
    showNavigationBarSetting: Boolean,
    alwaysShowNavigationBar: Boolean,
    onAlwaysShowNavigationBarChange: (Boolean) -> Unit,
) {
    with(state) {
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            LinkItem(
                Icons.Outlined.DarkMode,
                R.string.settings_theme,
                when (nightMode) {
                    ShizukuSettings.NIGHT_MODE_NO -> stringResource(R.string.settings_theme_light)
                    ShizukuSettings.NIGHT_MODE_YES -> stringResource(R.string.settings_theme_dark)
                    else -> stringResource(R.string.settings_theme_system)
                },
            ) {
                dialog = Theme
            }
            // Android 13 keeps the app's language itself, in the per-app language page this opens.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val context = LocalContext.current
                LinkItem(
                    Icons.Outlined.Translate,
                    R.string.settings_language,
                    LocalConfiguration.current.locales[0].displayName,
                ) {
                    val _ = runCatching {
                        context.startActivity(
                            Intent(
                                android.provider.Settings.ACTION_APP_LOCALE_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        )
                    }
                }
            }
            ThemeSwitchItem(
                Icons.Outlined.Palette,
                R.string.settings_use_system_color,
                R.string.settings_use_system_color_summary,
                ShizukuSettings.Keys.KEY_USE_SYSTEM_COLOR,
                useSystemColor,
            ) {
                useSystemColor = it
            }
            if (!useSystemColor) {
                LinkItem(
                    Icons.Outlined.Palette,
                    R.string.settings_accent_color,
                    stringResource(R.string.settings_accent_color_summary),
                ) {
                    dialog = Accent
                }
                LinkItem(
                    Icons.Outlined.Palette,
                    R.string.settings_palette_style,
                    stringResource(paletteLabelRes(paletteStyle)),
                ) {
                    dialog = Palette
                }
            }
            ThemeSwitchItem(
                Icons.Outlined.Contrast,
                R.string.settings_black_night_theme,
                R.string.settings_black_night_theme_summary,
                ShizukuSettings.Keys.KEY_BLACK_NIGHT_THEME,
                blackNight,
            ) {
                blackNight = it
            }
            if (blackNight) {
                ThemeSwitchItem(
                    Icons.Outlined.DarkMode,
                    R.string.settings_amoled_background_only,
                    R.string.settings_amoled_background_only_summary,
                    ShizukuSettings.Keys.KEY_AMOLED_BACKGROUND_ONLY,
                    blackNightBackgroundOnly,
                ) {
                    blackNightBackgroundOnly = it
                }
            }
            ThemeSwitchItem(
                Icons.Outlined.Tune,
                R.string.settings_high_contrast,
                R.string.settings_high_contrast_summary,
                ShizukuSettings.Keys.KEY_HIGH_CONTRAST,
                highContrast,
            ) {
                highContrast = it
            }
            if (showNavigationBarSetting) {
                SwitchItem(
                    Icons.Outlined.Visibility,
                    R.string.settings_always_show_navigation_bar,
                    stringResource(R.string.settings_always_show_navigation_bar_summary),
                    alwaysShowNavigationBar,
                    onChange = onAlwaysShowNavigationBarChange,
                )
            }
            // A watch has no scroll-to-top button.
            if (!LocalWatch.current) {
                SwitchItem(
                    Icons.Outlined.KeyboardArrowUp,
                    R.string.settings_show_scroll_to_top,
                    stringResource(R.string.settings_show_scroll_to_top_summary),
                    showScrollToTop,
                ) {
                    ShizukuSettings.setShowScrollToTop(it)
                    showScrollToTop = it
                }
            }
        }
    }
}

/** A switch over a theme preference: writes [key], updates the state through [onSet], then re-themes. */
@Composable
private fun SegmentedColumnScope.ThemeSwitchItem(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes summary: Int,
    key: String,
    checked: Boolean,
    onSet: (Boolean) -> Unit,
) {
    SwitchItem(icon, title, stringResource(summary), checked) {
        ShizukuSettings.getPreferences().edit { putBoolean(key, it) }
        onSet(it)
        ThemeState.refresh()
    }
}

@Composable
private fun AboutSection(state: SettingsState) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var extGuideOpen by remember { mutableStateOf(false) }
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        item {
            SegmentedListItem(
                centerSlots = true,
                leadingContent = { SettingsIcon(Icons.Outlined.Info) },
                headlineContent = { Text(stringResource(R.string.app_name)) },
                supportingContent = { Text(BuildConfig.VERSION_NAME) },
            )
        }
        item {
            SegmentedListItem(
                centerSlots = true,
                leadingContent = { SettingsIcon(Icons.Outlined.Code) },
                headlineContent = { Text(stringResource(R.string.package_label)) },
                supportingContent = { Text(context.packageName) },
            )
        }
        item {
            SegmentedListItem(
                centerSlots = true,
                leadingContent = { SettingsIcon(Icons.Outlined.SystemUpdate) },
                headlineContent = { Text(stringResource(R.string.check_for_updates)) },
                supportingContent = { Text(stringResource(R.string.check_for_updates_now)) },
                switchState = state.checkForUpdates,
                onSwitchChange = { enabled ->
                    ShizukuSettings.setCheckForUpdatesEnabled(enabled)
                    state.checkForUpdates = enabled
                    UpdateCheckWorker.schedule(context)
                },
                onClick = {
                    state.scope.launch { state.updateOffer = runCatching { UpdateHelper.checkForOffer() }.getOrNull() }
                },
            )
        }
        LinkItem(Icons.Outlined.MenuBook, R.string.settings_help, null) {
            CustomTabsHelper.launchUrlOrCopy(context, resources.getString(R.string.help_url))
        }
        LinkItem(
            Icons.Outlined.Widgets,
            R.string.ext_guide_title,
            stringResource(R.string.ext_guide_summary),
        ) {
            extGuideOpen = true
        }
        LinkItem(Icons.Outlined.BugReport, R.string.settings_report_bug, null) {
            context.startActivity(Intent(context, BugReportDialogActivity::class.java))
        }
        LinkItem(
            Icons.Outlined.Code,
            R.string.settings_source_code,
            stringResource(R.string.settings_source_code_note),
        ) {
            CustomTabsHelper.launchUrlOrCopy(context, resources.getString(R.string.repo_url))
        }
        LinkItem(
            Icons.Outlined.Coffee,
            R.string.settings_sponsor,
            stringResource(R.string.settings_sponsor_note),
        ) {
            CustomTabsHelper.launchUrlOrCopy(context, resources.getString(R.string.sponsor_url))
        }
        LinkItem(
            Icons.Outlined.Storefront,
            R.string.settings_shizustore,
            stringResource(R.string.settings_shizustore_note),
        ) {
            openShizuStore(context)
        }
    }

    state.updateOffer?.let { offer ->
        val installProgress by UpdateHelper.installProgress.collectAsState()
        UpdateDialog(
            release = offer,
            installProgress = installProgress,
            onUpdate = {
                val newApp = offer.newApp()
                if (newApp != null) {
                    state.updateOffer = null
                    MoveActivity.offer(context, newApp)
                    return@UpdateDialog
                }
                beyondScreens.launch {
                    try {
                        val _ = runCatching { UpdateHelper.update(offer) }
                    } finally {
                        state.updateOffer = null
                    }
                }
            },
            onDismiss = { state.updateOffer = null },
        )
    }

    if (extGuideOpen) {
        ExtensionGuideDialog(onDismiss = { extGuideOpen = false })
    }
}

private const val SHIZUSTORE_PACKAGE = "me.timschneeberger.shizustore"
private const val SHIZUSTORE_URL = "https://f-droid.org/packages/me.timschneeberger.shizustore/"

/**
 * ShizuStore itself when it is installed, else its F-Droid page. It has a launcher entry, so the manifest's launcher
 * query already makes it visible to `getLaunchIntentForPackage`.
 */
private fun openShizuStore(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(SHIZUSTORE_PACKAGE)
    if (launch != null) context.startActivity(launch) else CustomTabsHelper.launchUrlOrCopy(context, SHIZUSTORE_URL)
}

@Composable
private fun SettingsDialogs(state: SettingsState, onPickRoot: () -> Unit) {
    when (val open = state.dialog) {
        null -> Unit
        is Restart -> RestartDialog(state, open)
        CloseTcpInUse -> CloseTcpDialog(state, R.string.settings_tcp_mode_dialog_close_port)
        CloseTcpRequired -> CloseTcpDialog(state, R.string.settings_tcp_mode_dialog_close_port_loopback)
        LoopbackNeedsTcpMode ->
            ConfirmDialog(
                title = stringResource(R.string.start_method_loopback),
                message = stringResource(R.string.settings_loopback_needs_tcp_mode),
                onDismiss = { state.dialog = null },
                onConfirm = {
                    chooseStartMethod(ShizukuSettings.StartMethod.LOOPBACK)
                    state.dialog = null
                },
            )
        HideDeveloperOptions ->
            ConfirmDialog(
                title = stringResource(R.string.settings_adb_without_developer_options_confirm_title),
                message = stringResource(R.string.settings_adb_without_developer_options_confirm_message),
                onDismiss = { state.dialog = null },
                onConfirm = {
                    state.dialog = null
                    state.changeAdbWithoutDeveloperOptions(true)
                },
                confirmLabel = stringResource(R.string.turn_off),
            )
        is Battery -> BatteryDialog(state, open)
        is Restore -> RestoreDialog(state, open)
        Theme -> ThemeDialog(state)
        Accent -> AccentDialog(state)
        CustomAccent -> CustomAccentDialog(state)
        Palette -> PaletteDialog(state)
        TcpPort -> TcpPortDialog(state)
        StartMethod -> StartMethodDialog(state, onPickRoot)
    }
}

@Composable
private fun RestartDialog(state: SettingsState, open: SettingsDialog.Restart) {
    with(state) {
        val context = LocalContext.current
        ConfirmDialog(
            title = stringResource(R.string.settings_restart_dialog_title),
            onDismiss = { dialog = null },
            onConfirm = {
                open.action()
                dialog = null
                ShizukuReceiverStarter.start(
                    context,
                    forceStart = true,
                    userInitiated = true,
                    trigger = SETTINGS,
                )
            },
        ) {
            // The string carries <br><br><b> for the View UI; Compose draws markup literally, so the bold is put on
            // here.
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_restart_dialog_message))
                if (open.wifiNote) {
                    Text(
                        stringResource(R.string.settings_restart_dialog_message_wifi_required).stripHtmlTags(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun CloseTcpDialog(state: SettingsState, @StringRes message: Int) {
    with(state) {
        val context = LocalContext.current
        ConfirmDialog(
            title = stringResource(android.R.string.dialog_alert_title),
            message = stopWarning(stringResource(message), TCP_MODE),
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                scope.launch {
                    val port = EnvironmentUtils.getAdbTcpPort()
                    val outcome = if (port > 0) AdbStarter.stopTcp(port) else null
                    turnOffTcpMode()

                    if (outcome != null && outcome != CLOSED && outcome != NOT_LISTENING) {
                        Toast.makeText(context, closePortMessage(context, outcome), Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
    }
}

@Composable
private fun BatteryDialog(state: SettingsState, open: SettingsDialog.Battery) {
    with(state) {
        val context = LocalContext.current
        ConfirmDialog(
            title = stringResource(R.string.battery_optimization),
            message = stringResource(R.string.snackbar_battery_optimization_settings),
            onDismiss = { dialog = null },
            onConfirm = {
                SettingsHelper.requestIgnoreBatteryOptimizationsPrivileged(context)
                open.action()
                dialog = null
            },
            confirmLabel = stringResource(R.string.snackbar_action_fix),
        )
    }
}

@Composable
private fun RestoreDialog(state: SettingsState, open: SettingsDialog.Restore) {
    with(state) {
        val context = LocalContext.current
        val resources = LocalResources.current
        ConfirmDialog(
            title = stringResource(R.string.settings_backup_restore_title),
            message = stringResource(R.string.settings_backup_restore_message),
            onDismiss = {
                dialog = null
                open.backup.discard()
            },
            onConfirm = {
                dialog = null
                scope.launch {
                    val receipt = withContext(Dispatchers.IO) { AppBackup.restore(context, open.backup) }
                    val text =
                        if (receipt.failed.isEmpty()) {
                            resources.getString(R.string.settings_backup_restored)
                        } else {
                            resources.getString(
                                R.string.settings_backup_restored_partly,
                                AppBackup.parts(receipt.failed).joinToString { resources.getString(it) },
                            )
                        }
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                    ThemeState.refresh()
                    context.findActivity()?.recreate()
                }
            },
            confirmLabel = stringResource(R.string.restore),
        )
    }
}

@Composable
private fun ThemeDialog(state: SettingsState) {
    with(state) {
        ChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options =
                listOf(
                    ShizukuSettings.NIGHT_MODE_FOLLOW_SYSTEM.toString() to
                        stringResource(R.string.settings_theme_system),
                    ShizukuSettings.NIGHT_MODE_NO.toString() to stringResource(R.string.settings_theme_light),
                    ShizukuSettings.NIGHT_MODE_YES.toString() to stringResource(R.string.settings_theme_dark),
                ),
            selected = nightMode.toString(),
            onDismiss = { dialog = null },
            onSelect = {
                val value = it.toIntOrNull() ?: ShizukuSettings.NIGHT_MODE_FOLLOW_SYSTEM
                ShizukuSettings.getPreferences().edit { putInt(ShizukuSettings.Keys.KEY_NIGHT_MODE, value) }
                nightMode = value
                ThemeState.refresh()
                dialog = null
            },
        )
    }
}

@Composable
private fun AccentDialog(state: SettingsState) {
    with(state) {
        ChoiceDialog(
            title = stringResource(R.string.settings_accent_color),
            options =
                AccentChoices.map { (hex, label) -> hex to stringResource(label) } +
                    (CUSTOM_ACCENT to stringResource(R.string.settings_accent_custom)),
            selected = if (AccentChoices.any { it.first == accentColor }) accentColor else CUSTOM_ACCENT,
            onDismiss = { dialog = null },
            onSelect = { value ->
                if (value == CUSTOM_ACCENT) {
                    dialog = CustomAccent
                } else {
                    applyAccentColor(value)
                    dialog = null
                }
            },
        )
    }
}

@Composable
private fun PaletteDialog(state: SettingsState) {
    with(state) {
        ChoiceDialog(
            title = stringResource(R.string.settings_palette_style),
            options = PaletteStyles.map { it.name to stringResource(paletteLabelRes(it)) },
            selected = paletteStyle.name,
            onDismiss = { dialog = null },
            onSelect = { name ->
                runCatching { PaletteStyle.valueOf(name) }.getOrNull()?.let { applyPaletteStyle(it) }
                dialog = null
            },
        )
    }
}

@Composable
private fun CustomAccentDialog(state: SettingsState) {
    with(state) {
        var customAccentDraft by remember { mutableStateOf(accentColor) }
        val normalized = normalizedAccentHex(customAccentDraft)
        val invalid = customAccentDraft.isNotEmpty() && normalized == null
        AppAlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.settings_accent_custom_title)) },
            text = {
                OutlinedTextField(
                    value = customAccentDraft,
                    onValueChange = { input ->
                        val digits = input.filter { it.isHexDigit() }.take(ACCENT_DIGITS)
                        customAccentDraft = if (digits.isEmpty()) "" else "#$digits"
                    },
                    singleLine = true,
                    isError = invalid,
                    supportingText = {
                        Text(
                            stringResource(
                                if (invalid) R.string.settings_accent_custom_invalid
                                else R.string.settings_accent_custom_hint
                            )
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                )
            },
            confirmButton = {
                PillButton(
                    enabled = normalized != null,
                    onClick = {
                        normalized?.let { applyAccentColor(it) }
                        dialog = null
                    },
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                PillButtonQuiet(onClick = { dialog = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun TcpPortDialog(state: SettingsState) {
    with(state) {
        var draft by remember { mutableStateOf(tcpPort) }
        ConfirmDialog(
            title = stringResource(R.string.tcp_port),
            onDismiss = { dialog = null },
            onConfirm = {
                val value = draft.toIntOrNull()?.takeIf { it in 1..65535 }
                dialog = null
                if (value != null) {
                    val apply = {
                        ShizukuSettings.setTcpPort(value)
                        tcpPort = value.toString()
                    }
                    if (ShizukuStateMachine.isRunning() && tcpPortNeedsRestart(value)) {
                        dialog = SettingsDialog.Restart(wifiNote = false, action = apply)
                    } else {
                        apply()
                    }
                }
            },
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { s -> draft = s.filter { it.isDigit() }.take(PORT_DIGITS) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

@Composable
private fun StartMethodDialog(state: SettingsState, onPickRoot: () -> Unit) {
    with(state) {
        val noNetworkValue = ShizukuSettings.StartMethod.LOOPBACK.name
        // Loopback writes secure settings; once chosen it stays selectable so it can be left.
        val noNetworkUnavailable = !writeSecureSettings && !overLoopback
        val endsHold = stringResource(R.string.start_method_ends_hold)
        val endingHold =
            ShizukuSettings.StartMethod.entries
                .filter { NetworkHold.isSet() && ShizukuReceiverStarter.startAfterRestartNeedsWifi(it) }
                .associate { it.name to endsHold }
        ChoiceDialog(
            title = stringResource(R.string.settings_start_method),
            options =
                listOf(
                    ShizukuSettings.StartMethod.WIRELESS.name to stringResource(R.string.start_method_wireless),
                    noNetworkValue to stringResource(R.string.start_method_loopback),
                    ShizukuSettings.StartMethod.USB.name to stringResource(R.string.start_method_usb),
                    ShizukuSettings.StartMethod.ROOT.name to stringResource(R.string.start_method_root),
                ),
            selected = startMethod.name,
            unavailable = setOfNotNull(noNetworkValue.takeIf { noNetworkUnavailable }),
            supporting =
                mapOf(
                    noNetworkValue to
                        stringResource(
                            if (noNetworkUnavailable) R.string.settings_needs_write_secure_settings
                            else R.string.start_method_loopback_detail
                        ),
                    ShizukuSettings.StartMethod.ROOT.name to stringResource(R.string.start_method_root_detail),
                ) + endingHold,
            onDismiss = { dialog = null },
            onSelect = {
                val value = ShizukuSettings.StartMethod.entries.firstOrNull { method -> method.name == it } ?: USB
                if (value == ROOT) {
                    dialog = null
                    onPickRoot()
                } else if (tcpModeRuleFor(value) == REQUIRED && !tcpMode) {
                    dialog = LoopbackNeedsTcpMode
                } else {
                    chooseStartMethod(value)
                    dialog = null
                }
            },
        )
    }
}

private fun tcpPortNeedsRestart(port: Int): Boolean {
    val currentPort = EnvironmentUtils.getAdbTcpPort()
    return currentPort > 0 && currentPort != port
}

private fun closePortMessage(context: Context, outcome: AdbStarter.CloseOutcome): String =
    context.getString(if (outcome == KEY_STORE) R.string.adb_error_key_store else R.string.adb_error_stop_tcp)

@Composable
private fun SettingsIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(24.dp),
    )
}

private fun needsBatteryPrompt(context: Context): Boolean =
    !EnvironmentUtils.isTelevision() && !SettingsHelper.isIgnoringBatteryOptimizations(context)

@Composable
private fun ChoiceDialog(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    unavailable: Set<String> = emptySet(),
    supporting: Map<String, String> = emptyMap(),
) {
    val rows: @Composable () -> Unit = {
        options.forEach { (value, label) ->
            ChoiceRow(
                selected = value == selected,
                label = label,
                supporting = supporting[value],
                enabled = value !in unavailable,
                onClick = { onSelect(value) },
            )
        }
    }
    if (LocalWatch.current) {
        // A watch dialog window measures itself to its content, so the panel is given the full height.
        val watchHeight = watchWindowHeight()
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().height(watchHeight),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 16.dp)
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        rows()
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PillButtonQuiet(onClick = onDismiss) {
                            Text(stringResource(android.R.string.cancel))
                        }
                    }
                }
            }
        }
        return
    }

    CancelDialog(title, onDismiss = onDismiss) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            rows()
        }
    }
}
