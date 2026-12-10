package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.log.LabsEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.AutoStartGate
import moe.shizuku.manager.manage.BlockedGates
import moe.shizuku.manager.manage.FirewallKey
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.HidingVpn
import moe.shizuku.manager.manage.InstalledPackages
import moe.shizuku.manager.manage.PinnedApps
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.manage.firewallKey
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppFilterChip
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.AppStatusChips
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.ChoiceRow
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.DoneDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.FilterRow
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ProgressDialog
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SearchToggleButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.TitleWithSubtitle
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.packageLine
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat

/** Neither chip chosen means both. */
private enum class ToggleFilter {
    ALL,
    ALLOWED,
    BLOCKED,
}

private data class BulkToggleRequest(
    val block: Boolean,
    val packages: List<String>,
    val pinnedSkipped: Int,
)

private sealed interface BulkToggleState {
    data class Confirm(val request: BulkToggleRequest) : BulkToggleState

    data class Running(
        val request: BulkToggleRequest,
        val completed: Int,
        val failed: Int,
    ) : BulkToggleState

    data class Finished(val request: BulkToggleRequest, val failed: Int) : BulkToggleState
}

/** A switched-off mode keeps its list, dimmed to this: out of effect, but still readable and editable. */
internal const val GATE_OFF_ALPHA = 0.45f

/** Coroutines run in the screen's [scope], so a write is not cancelled by a dialog or row leaving. */
private class ToggleListState(
    val feature: AppToggleFeature,
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var apps by mutableStateOf<List<PackageInfo>>(emptyList())
    var blocked by mutableStateOf<Set<String>>(emptySet())
    /** [blocked] as the page loaded: rows sort by it, so a toggle leaves its row under the finger. */
    var loadedBlocked by mutableStateOf<Set<String>>(emptySet())
    var mobileOnly by mutableStateOf<Set<String>>(emptySet())
    var launcherless by mutableStateOf<Set<String>>(emptySet())
    var loading by mutableStateOf(true)
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var filter by mutableStateOf(ToggleFilter.ALL)
    // Hiding lists default to user apps so system packages do not bury them.
    var kind by mutableStateOf(if (feature.signal != null) ManageFilter.USER else ManageFilter.ALL)
    var version by mutableIntStateOf(0)
    var running by mutableStateOf(ShizukuStateMachine.isRunning())
    var vpnClient by mutableStateOf(HidingVpn.chosenVpnClient())
    var gateOn by mutableStateOf(readGate())
    var pickingVpn by mutableStateOf(false)
    var pinned by mutableStateOf(PinnedApps.all())
    var bulkMenu by mutableStateOf(false)
    var bulkToggle by mutableStateOf<BulkToggleState?>(null)

    // Hiding this setting takes down the shell that hid it, so the list cannot be applied.
    val carriesSession: Boolean
        get() = feature.signal?.let { Hiding.carriesSession(it) } == true

    val canReachPlatform: Boolean
        get() = !feature.needsShell || running

    /** A hiding list stays open while its mode is off: picking an app is what switches the mode back on. */
    val listEditable: Boolean
        get() = gateOn || feature.signal != null

    private fun readGate(): Boolean =
        feature.signal?.let { HidingLists.isSignalEnabled(it) } ?: BlockedGates.isEnabled(feature.name)

    fun slotKey(pi: PackageInfo): String = if (feature == FIREWALL) pi.firewallKey() else pi.packageName

    private suspend fun writeBlocked(packageName: String, shouldBlock: Boolean): Boolean =
        when {
            feature.signal != null -> HidingLists.setOnList(feature.signal, packageName, shouldBlock)
            feature == AUTOSTART -> AppOps.setOpBlocked(packageName, feature.op, shouldBlock)
            else -> AppFirewall.setNetworkBlocked(context, packageName, shouldBlock)
        }

    private suspend fun readBlockedOffMain() = withContext(Dispatchers.IO) { readBlocked(feature) }

    suspend fun load() {
        loading = true

        apps =
            withContext(Dispatchers.IO) {
                if (feature == FIREWALL) {
                    InstalledPackages.allUsers(context, 0)
                } else {
                    InstalledPackages.all(context, 0)
                }
            }
        blocked = readBlockedOffMain()
        loadedBlocked = blocked
        mobileOnly =
            withContext(Dispatchers.IO) {
                if (feature == FIREWALL) FirewallList.readFirewallMobileOnly() else emptySet()
            }
        running = ShizukuStateMachine.isRunning()
        // The watch may have stood down while Shizuku was away, and the hiding grants are first needed here.
        if (feature.signal != null) {
            withContext(Dispatchers.IO) { HidingGrants.ensureQuietly() }
            if (HidingLists.isActive()) withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
        }
        vpnClient = HidingVpn.chosenVpnClient()
        gateOn = readGate()
        loading = false
    }

    suspend fun loadLauncherless() {
        val current = apps
        launcherless =
            if (current.isEmpty()) {
                emptySet()
            } else {
                withContext(Dispatchers.IO) { InstalledPackages.launcherless(context, current) }
            }
    }

    /** The switch moves with the tap and the read-back settles it, so a refused change does not stick. */
    fun toggle(slot: String, shouldBlock: Boolean) {
        blocked = if (shouldBlock) blocked + slot else blocked - slot
        scope.launch {
            val applied =
                withContext(Dispatchers.IO) {
                    // With the gate off, a non-hiding list edits what is kept, not the platform.
                    if (feature.signal == null && !BlockedGates.isEnabled(feature.name)) {
                        keep(listOf(slot), shouldBlock)
                        true
                    } else {
                        writeBlocked(slot, shouldBlock)
                    }
                }
            if (!applied) {
                Log.event(LabsEvent(TOGGLE_FAILED, feature.name))
                Toast.makeText(context, R.string.app_action_failed, Toast.LENGTH_SHORT).show()
            }
            if (feature.signal != null) {
                withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
            }
            blocked = readBlockedOffMain()
            gateOn = readGate()
        }
    }

    private fun keep(packages: List<String>, block: Boolean) {
        val kept = BlockedGates.kept(feature.name)
        BlockedGates.setKept(feature.name, if (block) kept + packages else kept - packages.toSet())
    }

    fun setGate(checked: Boolean) {
        gateOn = checked
        scope.launch {
            var refused = false
            val now =
                withContext(Dispatchers.IO) {
                    val signal = feature.signal
                    when {
                        signal != null -> HidingLists.setSignalEnabled(signal, checked)
                        // Shared with the tile and widget, so all of them agree.
                        feature == AUTOSTART -> refused = !AutoStartGate.setOn(checked)
                        else -> refused = !setFirewallGate(checked)
                    }
                    HidingWatchService.refresh(context)
                    readBlocked(feature)
                }
            blocked = now
            if (refused) {
                Toast.makeText(context, R.string.labs_gate_stays_on, Toast.LENGTH_SHORT).show()
            }
            version++
        }
    }

    /**
     * The firewall has no rule of its own, so off records the list and unblocks it, on re-blocks it: a round trip
     * returns exactly what was there. False when an app would not unblock, and the gate stays on.
     */
    private suspend fun setFirewallGate(checked: Boolean): Boolean {
        val key = feature.name
        if (checked) {
            BlockedGates.kept(key).forEach { app -> writeBlocked(app, true) }
            BlockedGates.setEnabled(key, true)
            return true
        }
        // Off only once everything was actually unblocked (#101).
        val current = FirewallList.readFirewallBlockedInstalled()
        val stayed = current.filterNot { app -> writeBlocked(app, false) }
        if (stayed.isEmpty()) {
            BlockedGates.setKept(key, current)
            BlockedGates.setEnabled(key, false)
        } else {
            BlockedGates.setEnabled(key, true)
        }
        return stayed.isEmpty()
    }

    // Acts on what is shown, so a search chooses the subset; pins are exactly what bulk changes skip.
    fun beginBulk(block: Boolean, shown: List<PackageInfo>) {
        val packages = shown.map { slotKey(it) }.filterNot { it in pinned }
        if (packages.isEmpty()) return
        bulkMenu = false
        bulkToggle =
            BulkToggleState.Confirm(
                BulkToggleRequest(
                    block = block,
                    packages = packages,
                    pinnedSkipped = shown.count { it.packageName in pinned },
                )
            )
    }

    fun applyBulk(request: BulkToggleRequest) {
        bulkToggle = BulkToggleState.Running(request, 0, 0)
        scope.launch {
            var failed = 0
            if (feature.signal == null && !BlockedGates.isEnabled(feature.name)) {
                keep(request.packages, request.block)
                bulkToggle = BulkToggleState.Running(request, request.packages.size, 0)
            } else {
                request.packages.forEachIndexed { index, packageName ->
                    val applied =
                        withContext(Dispatchers.IO) {
                            runCatching { writeBlocked(packageName, request.block) }.getOrDefault(false)
                        }
                    if (!applied) {
                        failed++
                        Log.event(LabsEvent(BULK_TOGGLE_FAILED, feature.name, PackageName(packageName)))
                    }
                    bulkToggle = BulkToggleState.Running(request, index + 1, failed)
                }
                if (feature.signal != null) {
                    withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
                }
            }
            blocked = readBlockedOffMain()
            gateOn = readGate()
            bulkToggle = BulkToggleState.Finished(request, failed)
        }
    }

    fun toggleMobileOnly(slot: String, isMobileOnly: Boolean) {
        scope.launch {
            val changed =
                withContext(Dispatchers.IO) { AppFirewall.setFirewallMobileOnly(context, slot, !isMobileOnly) }
            if (!changed) {
                Toast.makeText(context, R.string.firewall_mobile_only_failed, Toast.LENGTH_SHORT).show()
            }
            mobileOnly = withContext(Dispatchers.IO) { FirewallList.readFirewallMobileOnly() }
            blocked = readBlockedOffMain()
        }
    }

    fun openWithHiding(signal: Signal, packageName: String) {
        scope.launch { withContext(Dispatchers.IO) { HidingOpening.openWithHiding(signal, packageName) } }
    }

    fun togglePin(packageName: String) {
        pinned = if (PinnedApps.toggle(packageName)) pinned + packageName else pinned - packageName
    }
}

private fun shownApps(
    state: ToggleListState,
    kinds: PackageKinds,
    sort: AppSortState,
    label: (PackageInfo) -> String,
): List<PackageInfo> {
    val byKind = kinds.select(state.kind, state.launcherless)
    val byState =
        when (state.filter) {
            ALL -> byKind
            BLOCKED -> byKind.filter { state.slotKey(it) in state.blocked }
            ALLOWED -> byKind.filter { state.slotKey(it) !in state.blocked }
        }
    val trimmed = state.query.trim()
    val searched =
        if (trimmed.isBlank()) {
            byState
        } else {
            byState.filter {
                label(it).contains(trimmed, ignoreCase = true) || it.packageName.contains(trimmed, ignoreCase = true)
            }
        }
    // Stable sorts: pinned first, then (unless kept in place) the apps the mode applies to.
    val ordered = searched.sortedForDisplay(sort.order) { label(it) }
    val pinnedFirst = ordered.sortedBy { it.packageName !in state.pinned }
    return if (sort.keepInPlace) pinnedFirst else pinnedFirst.sortedBy { state.slotKey(it) !in state.loadedBlocked }
}

@Composable
fun LabsToggleScreen(
    feature: AppToggleFeature,
    bottomPadding: Dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val pm = context.packageManager
    val scope = rememberCoroutineScope()
    val state = remember(feature) { ToggleListState(feature, context, scope) }
    val sort = rememberAppSort(feature.name)

    LaunchedEffect(state.version) { state.load() }
    LaunchedEffect(state.apps) { state.loadLauncherless() }

    val kinds = remember(state.apps) { PackageKinds(state.apps) }

    val shown =
        remember(
            state.apps,
            state.blocked,
            state.loadedBlocked,
            state.launcherless,
            kinds,
            state.query,
            state.filter,
            state.kind,
            state.pinned,
            sort.order,
            sort.keepInPlace,
        ) {
            shownApps(state, kinds, sort) { appLabel(pm, it) }
        }

    if (state.pickingVpn) VpnClientDialog(state)

    // On a watch the header has no room, so the menu sits on the chip row.
    val bulkActions: @Composable (Modifier) -> Unit = { modifier -> BulkMenu(state, shown, modifier) }

    val contentAlpha = if (state.listEditable) 1f else GATE_OFF_ALPHA

    Column(modifier = Modifier.fillMaxSize()) {
        ToggleTopBar(state, sort, onBack, bulkActions)

        // A tunnel does not say whose it is, so the VPN list is told which client to stop.
        if (feature.signal == VPN) VpnClientCard(state)

        // Two chip rows would leave a watch no list, so it keeps only the state row.
        if (!LocalWatch.current) KindChips(state, kinds, Modifier.alpha(contentAlpha))

        StateChips(state, Modifier.alpha(contentAlpha), bulkActions)

        ListSearch(
            query = state.query,
            onQueryChange = { state.query = it },
            hint = stringResource(R.string.search_apps),
            watchOpen = state.searchOpen,
            modifier = Modifier.alpha(contentAlpha),
            enabled = state.listEditable,
        )

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxSize().alpha(contentAlpha),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 4.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
            overlay = {
                when {
                    state.loading -> LoadingMessage()
                    shown.isEmpty() -> EmptyMessage(stringResource(emptyListRes(state)))
                }
            },
        ) {
            listNotes(state)
            items(shown, key = { it.rowKey() }) { pi -> ToggleRow(state, pi) }
        }
    }

    when (val bulk = state.bulkToggle) {
        is Confirm ->
            BulkConfirmDialog(
                feature = feature,
                request = bulk.request,
                onDismiss = { state.bulkToggle = null },
                onConfirm = { state.applyBulk(bulk.request) },
            )

        is Running -> BulkProgressDialog(feature, bulk)
        is Finished ->
            BulkResultDialog(
                feature = feature,
                state = bulk,
                onDismiss = { state.bulkToggle = null },
            )

        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToggleTopBar(
    state: ToggleListState,
    sort: AppSortState,
    onBack: () -> Unit,
    bulkActions: @Composable (Modifier) -> Unit,
) {
    val watch = LocalWatch.current
    TopAppBar(
        title = {
            TitleWithSubtitle(
                title = stringResource(state.feature.titleRes),
                subtitle =
                    if (state.gateOn) {
                        stringResource(state.feature.countRes, state.blocked.size)
                    } else {
                        stringResource(R.string.hiding_gate_kept, state.blocked.size)
                    },
            )
        },
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            BackButton(onClick = onBack)
        },
        actions = {
            ExpressiveSwitch(
                checked = state.gateOn,
                onCheckedChange = state::setGate,
                modifier = Modifier.padding(start = 4.dp),
            )
            if (!watch) {
                AppSortMenu(
                    onSortOrderChange = { sort.order = it },
                    keepInPlace = sort.keepInPlace,
                    onKeepInPlaceChange = { sort.keepInPlace = it },
                )
                bulkActions(Modifier.padding(end = 8.dp))
            }
        },
    )
}

@Composable
private fun BulkMenu(state: ToggleListState, shown: List<PackageInfo>, modifier: Modifier) {
    val hiding = state.feature.signal != null
    IconMenu(
        icon = Icons.Filled.MoreVert,
        contentDescription = stringResource(R.string.labs_bulk_actions),
        expanded = state.bulkMenu,
        onExpandedChange = { state.bulkMenu = it },
        modifier = modifier,
        enabled = shown.isNotEmpty() || state.pinned.isNotEmpty(),
    ) {
        val canBulk =
            state.listEditable &&
                !state.carriesSession &&
                state.canReachPlatform &&
                shown.any { it.packageName !in state.pinned }
        MenuItem(
            stringResource(if (hiding) R.string.labs_bulk_show_all else R.string.labs_bulk_allow_all),
            onClick = { state.beginBulk(false, shown) },
            enabled = canBulk,
        )
        MenuItem(
            stringResource(if (hiding) R.string.labs_bulk_hide_all else R.string.labs_bulk_block_all),
            onClick = { state.beginBulk(true, shown) },
            enabled = canBulk,
        )
        if (state.pinned.isNotEmpty()) {
            MenuItem(
                stringResource(R.string.labs_clear_pins),
                onClick = {
                    PinnedApps.clear()
                    state.pinned = emptySet()
                    state.bulkMenu = false
                },
            )
        }
    }
}

@Composable
private fun VpnClientCard(state: ToggleListState) {
    val pm = LocalContext.current.packageManager
    val label =
        state.vpnClient?.let { chosen ->
            state.apps.firstOrNull { it.packageName == chosen }?.let { appLabel(pm, it) } ?: chosen
        } ?: stringResource(R.string.hiding_vpn_client_none)
    SegmentedCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        ListItem(
            modifier = Modifier.clickable { state.pickingVpn = true },
            headlineContent = { Text(stringResource(R.string.hiding_vpn_client)) },
            supportingContent = { Text(label) },
            trailingContent = { Icon(Icons.Filled.ChevronRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun VpnClientDialog(state: ToggleListState) {
    val pm = LocalContext.current.packageManager
    val candidates = remember(state.apps) { HidingVpn.vpnCandidates() }
    AppAlertDialog(
        onDismissRequest = { state.pickingVpn = false },
        title = { Text(stringResource(R.string.hiding_vpn_client)) },
        text = {
            LazyColumn {
                items(
                    candidates.mapNotNull { pkg -> state.apps.firstOrNull { it.packageName == pkg } },
                    key = { it.rowKey() },
                ) { pi ->
                    ChoiceRow(
                        selected = pi.packageName == state.vpnClient,
                        label = appLabel(pm, pi),
                        supporting = pi.packageName,
                        leading = { AppIcon(pi) },
                        onClick = {
                            HidingVpn.chooseVpnClient(pi.packageName)
                            state.vpnClient = pi.packageName
                            state.pickingVpn = false
                            state.version++
                        },
                    )
                }
            }
        },
        confirmButton = {
            PillButtonQuiet(onClick = { state.pickingVpn = false }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

/** Every chip gets an equal slot and shrinks its label to fit: a wide font changes the text size, not the rows. */
@Composable
private fun KindChips(state: ToggleListState, kinds: PackageKinds, modifier: Modifier) {
    FilterRow(modifier) {
        ManageFilter.entries.forEach { option ->
            AppFilterChip(
                modifier = Modifier.weight(1f),
                label = stringResource(option.labelRes()),
                count = kinds.count(option, state.launcherless),
                selected = state.kind == option,
                enabled = state.listEditable,
                onClick = { state.kind = option },
            )
        }
    }
}

@Composable
private fun StateChips(state: ToggleListState, modifier: Modifier, bulkActions: @Composable (Modifier) -> Unit) {
    FilterRow(modifier) {
        AppFilterChip(
            modifier = Modifier.weight(1f),
            label = stringResource(state.feature.offLabelRes),
            count = state.apps.count { state.slotKey(it) !in state.blocked },
            selected = state.filter == ALLOWED,
            enabled = state.listEditable,
            onClick = { state.filter = toggled(state.filter, ALLOWED) },
        )
        AppFilterChip(
            modifier = Modifier.weight(1f),
            label = stringResource(state.feature.onLabelRes),
            count = state.apps.count { state.slotKey(it) in state.blocked },
            selected = state.filter == BLOCKED,
            enabled = state.listEditable,
            onClick = { state.filter = toggled(state.filter, BLOCKED) },
        )
        if (LocalWatch.current) {
            SearchToggleButton(
                open = state.searchOpen,
                onOpenChange = {
                    state.searchOpen = it
                    if (!it) state.query = ""
                },
                contentDescription = stringResource(R.string.search_apps),
            )
            bulkActions(Modifier)
        }
    }
}

private fun toggled(current: ToggleFilter, tapped: ToggleFilter): ToggleFilter = if (current == tapped) ALL else tapped

private fun LazyListScope.listNotes(state: ToggleListState) {
    if (state.carriesSession) {
        item {
            Text(
                text =
                    stringResource(
                        if (state.feature == HIDE_WIRELESS_DEBUGGING) {
                            R.string.hiding_carries_session_wireless
                        } else {
                            R.string.hiding_carries_session_usb
                        }
                    ),
                modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }

    if (state.pinned.isNotEmpty()) {
        item {
            Text(
                text = stringResource(R.string.labs_pinned_note),
                modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ToggleRow(state: ToggleListState, pi: PackageInfo) {
    val pm = LocalContext.current.packageManager
    val watch = LocalWatch.current
    val slot = state.slotKey(pi)
    val isBlocked = slot in state.blocked
    SegmentedCard {
        ListItem(
            leadingContent = { AppIcon(pi) },
            headlineContent = { Text(appLabel(pm, pi)) },
            supportingContent = {
                AppRowLine(pi.packageLine()) {
                    if (!watch) RowExtras(state, pi, slot, isBlocked)
                    ExpressiveSwitch(
                        checked = isBlocked,
                        enabled = state.canReachPlatform && !state.carriesSession && state.listEditable,
                        onCheckedChange = { checked -> state.toggle(slot, checked) },
                    )
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Left off a watch, where they leave the package name no room. */
@Composable
private fun RowExtras(state: ToggleListState, pi: PackageInfo, slot: String, isBlocked: Boolean) {
    // A check made during startup is only beaten by hiding first, then launching.
    val openWithHiding =
        state.feature.signal?.takeIf { isBlocked && state.gateOn && !state.carriesSession && state.canReachPlatform }
    if (openWithHiding != null) {
        IconAction(Icons.Outlined.OpenInNew, contentDescription = stringResource(R.string.hiding_open_with_hiding)) {
            state.openWithHiding(openWithHiding, pi.packageName)
        }
    }

    AppStatusChips(
        pi,
        hidden = FirewallKey.userIdOf(slot) == UserHandleCompat.myUserId() && pi.packageName in state.launcherless,
    )
    if (state.feature == FIREWALL && AppFirewall.supportsMobileOnly()) {
        MobileOnlyButton(state, slot)
    }
    val isPinned = pi.packageName in state.pinned
    IconButton(onClick = { state.togglePin(pi.packageName) }) {
        Icon(
            Icons.Outlined.PushPin,
            contentDescription = stringResource(if (isPinned) R.string.unpin_app else R.string.pin_app),
            tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MobileOnlyButton(state: ToggleListState, slot: String) {
    val isMobileOnly = slot in state.mobileOnly
    IconButton(
        enabled = state.gateOn && state.canReachPlatform,
        onClick = { state.toggleMobileOnly(slot, isMobileOnly) },
    ) {
        Icon(
            Icons.Outlined.SignalCellularAlt,
            contentDescription =
                stringResource(if (isMobileOnly) R.string.firewall_mobile_only_on else R.string.all_networks),
            tint = if (isMobileOnly) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@StringRes
private fun emptyListRes(state: ToggleListState): Int =
    when {
        !state.running && state.feature.needsShell -> R.string.apps_needs_shizuku
        state.query.isNotBlank() -> R.string.apps_no_match
        state.filter == BLOCKED -> state.feature.emptyRes
        state.kind != ALL -> R.string.apps_filter_empty
        else -> R.string.apps_empty
    }

@Composable
private fun BulkConfirmDialog(
    feature: AppToggleFeature,
    request: BulkToggleRequest,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConfirmDialog(
        title = stringResource(R.string.labs_bulk_confirm_title),
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        confirmLabel = stringResource(R.string.apply),
    ) {
        Column {
            Text(stringResource(R.string.labs_bulk_confirm_count, request.packages.size))
            Text(bulkStateText(feature, request))
            if (request.pinnedSkipped > 0) {
                Text(
                    stringResource(
                        R.string.labs_bulk_confirm_pinned,
                        request.pinnedSkipped,
                    )
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.labs_bulk_confirm_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BulkProgressDialog(feature: AppToggleFeature, state: BulkToggleState.Running) {
    val total = state.request.packages.size
    ProgressDialog(
        title = stringResource(R.string.labs_bulk_progress_title),
        fraction = if (total == 0) 0f else state.completed.toFloat() / total,
        caption = stringResource(R.string.labs_bulk_progress, state.completed, total),
    ) {
        Text(
            bulkStateText(feature, state.request),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun BulkResultDialog(
    feature: AppToggleFeature,
    state: BulkToggleState.Finished,
    onDismiss: () -> Unit,
) {
    val changed = state.request.packages.size - state.failed
    DoneDialog(title = stringResource(R.string.labs_bulk_result_title), onDismiss = onDismiss) {
        Text(
            stringResource(R.string.labs_bulk_result_summary, changed, state.failed),
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            bulkStateText(feature, state.request),
            style = MaterialTheme.typography.bodySmall,
        )
        if (state.request.pinnedSkipped > 0) {
            Text(
                stringResource(
                    R.string.labs_bulk_confirm_pinned,
                    state.request.pinnedSkipped,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (state.failed > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                stringResource(R.string.labs_bulk_failed_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal suspend fun readBlocked(feature: AppToggleFeature): Set<String> =
    when {
        feature.signal != null -> HidingLists.appsFor(feature.signal)

        !BlockedGates.isEnabled(feature.name) -> BlockedGates.kept(feature.name)

        feature == AUTOSTART -> AppOps.readOpDeniedInstalled(feature.op)

        else -> FirewallList.readFirewallBlockedInstalled()
    }

@Composable
private fun bulkStateText(feature: AppToggleFeature, request: BulkToggleRequest): String =
    stringResource(
        R.string.labs_bulk_confirm_state,
        stringResource(if (request.block) feature.onLabelRes else feature.offLabelRes),
    )
