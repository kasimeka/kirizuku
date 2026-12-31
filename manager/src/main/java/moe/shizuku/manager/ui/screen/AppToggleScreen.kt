package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.HidingVpn
import moe.shizuku.manager.manage.PinnedApps
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.AppStatusChips
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarSearchToggle
import moe.shizuku.manager.ui.component.BarSwitch
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ChoiceRow
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.DoneDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.PinAppButton
import moe.shizuku.manager.ui.component.ProgressDialog
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.warmAppLabels
import moe.shizuku.manager.ui.filter.DisplayAction
import moe.shizuku.manager.ui.filter.FilterButton
import moe.shizuku.manager.ui.filter.FilterPills
import moe.shizuku.manager.ui.filter.FilterSheet
import moe.shizuku.manager.ui.filter.ListFilter
import moe.shizuku.manager.ui.filter.ListFilterState
import moe.shizuku.manager.ui.filter.Switched
import moe.shizuku.manager.ui.filter.rememberListFilter
import moe.shizuku.manager.ui.filter.showsOnly
import moe.shizuku.manager.ui.filter.stateField
import moe.shizuku.manager.ui.selection.SelectionAction
import moe.shizuku.manager.ui.selection.SelectionActions
import moe.shizuku.manager.ui.selection.SelectionCard
import moe.shizuku.manager.ui.selection.SelectionState
import moe.shizuku.manager.ui.selection.SelectionTopBar
import moe.shizuku.manager.ui.selection.selectionClicks
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.ui.PackageChangesEffect
import moe.shizuku.manager.users.ui.ownUserDefault
import moe.shizuku.manager.users.ui.rememberUserField
import moe.shizuku.manager.users.ui.rowKey
import moe.shizuku.manager.users.userPackageOrOwn
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.beyondScreens

private data class BulkToggleRequest(
    val block: Boolean,
    val packages: List<UserPackage>,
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

/** By list, and not a screen's: a change of many apps goes on when the page is left or drawn anew. */
private val bulkToggles = mutableStateMapOf<String, BulkToggleState>()

/** Coroutines run in the screen's [scope], so a write is not cancelled by a dialog or row leaving. */
private class ToggleListState(
    val feature: AppToggleFeature,
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var apps by mutableStateOf<List<PackageInfo>>(emptyList())
    var blocked by mutableStateOf<Set<UserPackage>>(emptySet())
    /** [blocked] as the page loaded: rows sort by it, so a toggle leaves its row under the finger. */
    var loadedBlocked by mutableStateOf<Set<UserPackage>>(emptySet())
    var mobileOnly by mutableStateOf<Set<UserPackage>>(emptySet())
    var launcherless by mutableStateOf<Set<String>>(emptySet())
    var loading by mutableStateOf(true)
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var version by mutableIntStateOf(0)
    var running by mutableStateOf(ShizukuStateMachine.isRunning())
    var vpnClient by mutableStateOf(HidingVpn.chosenVpnClient())
    var gateOn by mutableStateOf(readGate())
    var pickingVpn by mutableStateOf(false)
    var pinned by mutableStateOf(PinnedApps.all())
    var loadedPinned by mutableStateOf(pinned)
    val selection = SelectionState<UserPackage>()
    private var togglesUnderWay = 0

    var bulkToggle: BulkToggleState?
        get() = bulkToggles[feature.name]
        set(value) {
            if (value == null) bulkToggles -= feature.name else bulkToggles[feature.name] = value
        }

    // Hiding this setting takes down the shell that hid it, so the list cannot be applied.
    val carriesSession: Boolean
        get() = feature is HidingList && Hiding.carriesSession(feature.signal)

    val canReachPlatform: Boolean
        get() = !feature.needsShell || running

    private fun readGate(): Boolean =
        // A hiding list has no switch: it hides from what it names, and an empty one hides nothing.
        feature is HidingList || BlockedGates.isEnabled(feature.name)

    /** Every list acts per copy; an app without application info is read as this user's. */
    fun slotKey(pi: PackageInfo): UserPackage = pi.userPackageOrOwn()

    /** With the gate off, a non-hiding list edits what is kept, not the platform. */
    private suspend fun writeBlocked(app: UserPackage, shouldBlock: Boolean): Boolean =
        when (feature) {
            is HidingList -> HidingLists.setOnList(feature.signal, app, shouldBlock)
            is BlockList ->
                BlockedGates.choose(feature.name, app, shouldBlock) { feature.setBlocked(context, app, shouldBlock) }
        }

    private suspend fun readBlockedOffMain() = withContext(Dispatchers.IO) { readBlocked(feature) }

    suspend fun load() {
        loading = true

        apps = withContext(Dispatchers.IO) { UserApps.installed(context, 0) }
        blocked = readBlockedOffMain()
        loadedBlocked = blocked
        pinned = PinnedApps.all()
        loadedPinned = pinned
        mobileOnly =
            withContext(Dispatchers.IO) {
                (feature as? BlockList)?.mobileOnly?.read().orEmpty()
            }
        running = ShizukuStateMachine.isRunning()
        warmAppLabels(context.packageManager, apps)
        vpnClient = HidingVpn.chosenVpnClient()
        gateOn = readGate()
        loading = false
        // After the list shows: neither changes it. The watch may have stood down while Shizuku was away, and the
        // hiding grants are first needed here.
        if (feature is HidingList) {
            withContext(Dispatchers.IO) {
                HidingGrants.ensureQuietly()
                if (HidingLists.isActive()) HidingWatchService.refresh(context)
            }
        }
    }

    suspend fun reread() {
        blocked = readBlockedOffMain()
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
    fun toggle(slot: UserPackage, shouldBlock: Boolean) {
        blocked = if (shouldBlock) blocked + slot else blocked - slot
        togglesUnderWay++
        // The hiding watch is told even when the page is left at once.
        beyondScreens.launch {
            val applied =
                withContext(Dispatchers.IO) { runCatching { writeBlocked(slot, shouldBlock) }.getOrDefault(false) }
            if (!applied) {
                Log.event(LabsEvent(TOGGLE_FAILED, feature.name))
                Toast.makeText(context, R.string.app_action_failed, Toast.LENGTH_SHORT).show()
            }
            if (feature is HidingList) {
                withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
            }
            // Read before the last one is written, it would move the other rows back for a moment.
            if (--togglesUnderWay == 0) blocked = readBlockedOffMain()
        }
    }

    fun setGate(checked: Boolean) {
        val list = requireNotNull(feature as? BlockList) { "A hiding list has no switch" }
        gateOn = checked
        scope.launch {
            val (reached, now) =
                withContext(Dispatchers.IO) {
                    val reached = list.setGate(context, checked)
                    reached to readBlocked(list)
                }
            blocked = now
            // As saved, not as asked: a write that failed can leave the gate either way.
            gateOn = BlockedGates.isEnabled(feature.name)
            if (!reached) {
                val message = if (checked) R.string.labs_gate_not_all_blocked else R.string.labs_gate_stays_on
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
            version++
        }
    }

    /** Acts on the selected rows shown, so a filter or search narrows it; pins are exactly what bulk changes skip. */
    fun beginBulk(block: Boolean, shown: List<UserPackage>) {
        val packages = selection.targets(shown, pinned)
        if (packages.isEmpty()) return
        bulkToggle =
            BulkToggleState.Confirm(
                BulkToggleRequest(
                    block = block,
                    packages = packages,
                    pinnedSkipped = selection.targets(shown).size - packages.size,
                )
            )
    }

    fun applyBulk(request: BulkToggleRequest) {
        bulkToggle = BulkToggleState.Running(request, 0, 0)
        beyondScreens.launch {
            var failed = 0
            request.packages.forEachIndexed { index, app ->
                val applied =
                    withContext(Dispatchers.IO) {
                        runCatching { writeBlocked(app, request.block) }.getOrDefault(false)
                    }
                if (!applied) {
                    failed++
                    Log.event(LabsEvent(BULK_TOGGLE_FAILED, feature.name, PackageName(app.packageName)))
                }
                bulkToggle = BulkToggleState.Running(request, index + 1, failed)
            }
            if (feature is HidingList) {
                withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
            }
            blocked = readBlockedOffMain()
            selection.clear()
            bulkToggle = BulkToggleState.Finished(request, failed)
        }
    }

    fun toggleMobileOnly(lane: MobileOnly, slot: UserPackage, isMobileOnly: Boolean) {
        scope.launch {
            val changed = withContext(Dispatchers.IO) { lane.set(context, slot, !isMobileOnly) }
            if (!changed) {
                Toast.makeText(context, R.string.firewall_mobile_only_failed, Toast.LENGTH_SHORT).show()
            }
            mobileOnly = withContext(Dispatchers.IO) { lane.read() }
            blocked = readBlockedOffMain()
        }
    }

    fun openWithHiding(signal: Signal, packageName: String) {
        scope.launch { withContext(Dispatchers.IO) { HidingOpening.openWithHiding(signal, packageName) } }
    }

    fun togglePin(app: UserPackage) {
        pinned = if (PinnedApps.toggle(app)) pinned + app else pinned - app
    }
}

private fun shownApps(
    state: ToggleListState,
    filter: ListFilterState<PackageInfo>,
    sort: AppSortState,
    label: (PackageInfo) -> String,
): List<PackageInfo> {
    val byState = state.apps.filter(filter::matches)
    val trimmed = state.query.trim()
    val searched =
        if (trimmed.isBlank()) {
            byState
        } else {
            byState.filter {
                label(it).contains(trimmed, ignoreCase = true) || it.packageName.contains(trimmed, ignoreCase = true)
            }
        }
    // Stable sorts: pinned first (snapshotted on load so toggling a pin never jumps rows), then (unless kept in place)
    // the apps the mode applies to.
    val ordered = searched.sortedForDisplay(sort.order) { label(it) }
    val pinnedFirst = ordered.sortedBy { state.slotKey(it) !in state.loadedPinned }
    return if (sort.keepInPlace) pinnedFirst else pinnedFirst.sortedBy { state.slotKey(it) !in state.loadedBlocked }
}

@Composable
fun AppToggleScreen(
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
    val isBulkOver = state.bulkToggle is BulkToggleState.Finished
    LaunchedEffect(isBulkOver) { if (isBulkOver) state.reread() }
    // Without Shizuku most lists can only be looked at.
    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = { state.running = it == RUNNING }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }
    PackageChangesEffect { state.version++ }

    val rowUsers = remember(state.apps) { state.apps.mapTo(HashSet()) { state.slotKey(it).user } }
    val filter =
        rememberListFilter(
            feature.name,
            listOf(
                rememberUserField(rowUsers) { pi: PackageInfo -> state.slotKey(pi).user },
                kindField(state.launcherless),
                stateField(feature.offLabelRes, feature.onLabelRes) { pi: PackageInfo ->
                    state.slotKey(pi) in state.blocked
                },
            ),
            defaults = KIND_DEFAULT + ownUserDefault(),
        )

    val shown =
        remember(
            state.apps,
            state.blocked,
            state.loadedBlocked,
            state.launcherless,
            state.query,
            filter.value,
            state.loadedPinned,
            sort.order,
            sort.keepInPlace,
        ) {
            shownApps(state, filter, sort) { appLabel(pm, it) }
        }

    if (state.pickingVpn) VpnClientDialog(state)

    val contentAlpha = if (state.gateOn) 1f else GATE_OFF_ALPHA

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.selection.active) {
            ToggleSelectionBar(state, shown.map(state::slotKey))
        } else {
            ToggleTopBar(state, sort, filter, onBack)
        }

        // A tunnel does not say whose it is, so the VPN list is told which client to stop.
        if (feature == HidingList.HIDE_VPN) VpnClientCard(state)

        FilterPills(filter, Modifier.alpha(contentAlpha), enabled = state.gateOn)

        ListSearch(
            query = state.query,
            onQueryChange = { state.query = it },
            hint = stringResource(R.string.search_apps),
            watchOpen = state.searchOpen,
            modifier = Modifier.alpha(contentAlpha),
            enabled = state.gateOn,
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
                    shown.isEmpty() -> EmptyMessage(stringResource(emptyListRes(state, filter.value)))
                }
            },
        ) {
            listNotes(state)
            items(shown, key = { it.rowKey() }) { pi -> ToggleRow(state, pi) }
        }
    }

    FilterSheet(filter, state.apps)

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

@Composable
private fun ToggleTopBar(
    state: ToggleListState,
    sort: AppSortState,
    filter: ListFilterState<PackageInfo>,
    onBack: () -> Unit,
) {
    ScreenTopBar(
        BarTitle.Text(
            stringResource(state.feature.titleRes),
            if (state.gateOn) {
                stringResource(state.feature.countRes, state.blocked.size)
            } else {
                stringResource(R.string.hiding_gate_kept, state.blocked.size)
            },
        ),
        navigation = BarNavigation.Back(onBack),
        watchSearch =
            BarSearchToggle(
                open = state.searchOpen,
                onOpenChange = {
                    state.searchOpen = it
                    if (!it) state.query = ""
                },
                contentDescription = stringResource(R.string.search_apps),
            ),
        // A hiding list has no gate: it hides from what it names.
        switch = if (state.feature is BlockList) BarSwitch(state.gateOn, state::setGate) else null,
        filter = { FilterButton(filter, enabled = state.gateOn) },
        display = {
            AppDisplayButton(sort) {
                KeepInPlaceSwitch(sort)
                if (state.pinned.isNotEmpty()) {
                    DisplayAction(stringResource(R.string.labs_clear_pins)) {
                        PinnedApps.clear()
                        state.pinned = emptySet()
                        state.loadedPinned = emptySet()
                    }
                }
            }
        },
    )
}

/** Hiding lists hide and show; the others block and allow. Pins are skipped and say so in the confirmation. */
@Composable
private fun ToggleSelectionBar(state: ToggleListState, shown: List<UserPackage>) {
    val hiding = state.feature is HidingList
    val count = state.selection.targets(shown, state.pinned).size
    val canBulk = state.gateOn && !state.carriesSession && state.canReachPlatform && count > 0
    SelectionTopBar(state.selection, shown) {
        SelectionActions(
            count,
            SelectionAction(stringResource(if (hiding) R.string.show else R.string.allow), canBulk) {
                state.beginBulk(false, shown)
            },
            SelectionAction(stringResource(if (hiding) R.string.hide else R.string.block), canBulk) {
                state.beginBulk(true, shown)
            },
        )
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
            content = { Text(stringResource(R.string.hiding_vpn_client)) },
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

private fun LazyListScope.listNotes(state: ToggleListState) {
    if (state.carriesSession) {
        item {
            Text(
                text =
                    stringResource(
                        if (state.feature == HidingList.HIDE_WIRELESS_DEBUGGING) {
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

    val mobileOnly = (state.feature as? BlockList)?.mobileOnly
    if (mobileOnly != null && mobileOnly.isSupported()) {
        item {
            Text(
                text = stringResource(R.string.firewall_scope_note),
                modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    val selected = state.selection.isSelected(slot)
    val isPinned = slot in state.pinned
    SelectionCard(selected) {
        SegmentedListItem(
            modifier = Modifier.selectionClicks(state.selection, slot),
            focusableOnTelevision = false,
            leadingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!watch) PinAppButton(isPinned, onClick = { state.togglePin(slot) })
                    AppIcon(pi)
                }
            },
            headlineContent = { Text(appLabel(pm, pi)) },
            supportingContent = {
                val isMobileOnly = slot in state.mobileOnly
                val mobileOnly =
                    (state.feature as? BlockList)?.mobileOnly?.takeIf {
                        !watch && (isBlocked || isMobileOnly) && it.isSupported()
                    }
                Column {
                    AppRowLine(pi.packageName) {
                        if (!watch) RowExtras(state, pi, slot, isBlocked)
                    }
                    if (mobileOnly != null) {
                        FirewallScopeRow(state, mobileOnly, slot, isMobileOnly)
                    }
                }
            },
            trailingContent = {
                if (state.selection.active) {
                    Checkbox(checked = selected, onCheckedChange = null)
                } else {
                    ExpressiveSwitch(
                        checked = isBlocked,
                        enabled = state.canReachPlatform && !state.carriesSession && state.gateOn,
                        onCheckedChange = { checked -> state.toggle(slot, checked) },
                    )
                }
            },
            centerSlots = true,
        )
    }
}

/** Left off a watch, where they leave the package name no room. */
@Composable
private fun RowExtras(state: ToggleListState, pi: PackageInfo, slot: UserPackage, isBlocked: Boolean) {
    // A check made during startup is only beaten by hiding first, then launching. This app can launch only the
    // copy in its own user. Not after a stop, when nothing would put the settings back.
    val openWithHiding =
        (state.feature as? HidingList)?.signal?.takeIf {
            isBlocked &&
                state.gateOn &&
                !state.carriesSession &&
                state.canReachPlatform &&
                slot.isOwn() &&
                BackgroundPart.HIDING_WATCH.mayRunNow()
        }
    if (openWithHiding != null) {
        IconAction(Icons.Outlined.OpenInNew, contentDescription = stringResource(R.string.hiding_open_with_hiding)) {
            state.openWithHiding(openWithHiding, pi.packageName)
        }
    }

    AppStatusChips(
        pi,
        hidden = slot.isOwn() && pi.packageName in state.launcherless,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirewallScopeRow(
    state: ToggleListState,
    lane: MobileOnly,
    slot: UserPackage,
    isMobileOnly: Boolean,
) {
    val enabled = state.gateOn && state.canReachPlatform
    FlowRow(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text(
            text = stringResource(R.string.firewall_block_scope_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        FilterChip(
            selected = isMobileOnly,
            enabled = enabled,
            onClick = { if (!isMobileOnly) state.toggleMobileOnly(lane, slot, isMobileOnly = false) },
            label = { Text(stringResource(R.string.firewall_block_mobile_data), maxLines = 1, softWrap = false) },
        )
        FilterChip(
            selected = !isMobileOnly,
            enabled = enabled,
            onClick = { if (isMobileOnly) state.toggleMobileOnly(lane, slot, isMobileOnly = true) },
            label = { Text(stringResource(R.string.all_networks), maxLines = 1, softWrap = false) },
        )
    }
}

@StringRes
private fun emptyListRes(state: ToggleListState, filter: ListFilter): Int =
    when {
        !state.running && state.feature.needsShell -> R.string.apps_needs_shizuku
        state.query.isNotBlank() -> R.string.apps_no_match
        filter.showsOnly(Switched.ON) -> state.feature.emptyRes
        filter.clauses.isNotEmpty() -> R.string.apps_filter_empty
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

internal suspend fun readBlocked(feature: AppToggleFeature): Set<UserPackage> =
    when (feature) {
        is HidingList -> HidingLists.appsFor(feature.signal)

        is BlockList ->
            if (BlockedGates.isEnabled(feature.name)) feature.readBlocked() else BlockedGates.kept(feature.name)
    }

@Composable
private fun bulkStateText(feature: AppToggleFeature, request: BulkToggleRequest): String =
    stringResource(
        R.string.labs_bulk_confirm_state,
        stringResource(if (request.block) feature.onLabelRes else feature.offLabelRes),
    )
