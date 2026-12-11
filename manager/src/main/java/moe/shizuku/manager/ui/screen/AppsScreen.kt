package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.ClientProcessInfo
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.authorization.GrantDurationUnit
import moe.shizuku.manager.authorization.GrantLifetime
import moe.shizuku.manager.authorization.RemainingTime
import moe.shizuku.manager.authorization.TemporaryGrantPreset
import moe.shizuku.manager.authorization.TemporaryGrants
import moe.shizuku.manager.authorization.labelRes
import moe.shizuku.manager.authorization.parseCustomGrantLifetime
import moe.shizuku.manager.authorization.remainingTime
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppFilterChip
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.AppStatusChips
import moe.shizuku.manager.ui.component.CenteredMessage
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.FilterRow
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ProcessCountChip
import moe.shizuku.manager.ui.component.RefreshBox
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.SelectionTopBar
import moe.shizuku.manager.ui.component.TelevisionRefreshButton
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.packageLine
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.utils.ShizukuStateMachine

private enum class AppFilter {
    ALL,
    GRANTED,
    REVOKED;

    fun toggledFrom(current: AppFilter): AppFilter = if (current == this) ALL else this
}

@Stable
private class AppsState(
    private val context: Context,
    private val scope: CoroutineScope,
    val snackbarHostState: SnackbarHostState,
) {
    var all by mutableStateOf<List<PackageInfo>>(emptyList())
    var query by mutableStateOf("")
    var selected by mutableStateOf(setOf<String>())
    var version by mutableIntStateOf(0)
    var searchOpen by mutableStateOf(false)
    var filter by mutableStateOf(AppFilter.ALL)
    var pendingBatch by mutableStateOf<Boolean?>(null)
    var pendingToggleAll by mutableStateOf<Boolean?>(null)
    var permissionLimited by mutableStateOf(false)
    var loading by mutableStateOf(true)
    var running by mutableStateOf(ShizukuStateMachine.isRunning())
    // While set, the list is re-read behind the rows on screen, so it never blinks back to blank.
    var refreshing by mutableStateOf(false)
    var refreshKey by mutableIntStateOf(0)

    /** Null while Shizuku is not running or its answer could not be read: then there is no switch to show. */
    var accessPaused by mutableStateOf<Boolean?>(null)

    var clientProcessesByUid by mutableStateOf<Map<Int, List<ClientProcessInfo>>>(emptyMap())
    var expandedProcessUid by mutableStateOf<Int?>(null)
    var pendingStopProcess by mutableStateOf<ClientProcessInfo?>(null)
    var pendingGrant by mutableStateOf<PackageInfo?>(null)
    var temporaryExpiries by mutableStateOf<Map<Int, Long>>(emptyMap())
    var clockMs by mutableLongStateOf(System.currentTimeMillis())

    private var loadedFor: Pair<Boolean, Int>? = null
    var permanentGrantedNames by mutableStateOf(emptySet<String>())

    val selectionMode: Boolean
        get() = selected.isNotEmpty()

    suspend fun load() {
        // A pull re-reads by definition; everything else reads once per version.
        val isRefresh = refreshing
        if (!isRefresh && loadedFor == (running to version)) return

        loading = true
        val (revoked, expiries) =
            withContext(Dispatchers.IO) {
                TemporaryGrants.sweepExpired(context) to TemporaryGrants.expiries(context)
            }
        val loaded =
            withContext(Dispatchers.IO) {
                runCatching { AuthorizationManager.getPackages(exclude = listOf(context.packageName)) }
                    .getOrDefault(emptyList())
            }
        all = loaded
        accessPaused = withContext(Dispatchers.IO) { AuthorizationManager.accessState()?.policy?.paused }
        clientProcessesByUid =
            withContext(Dispatchers.IO) {
                val uids = loaded.mapNotNull { it.applicationInfo?.uid }.distinct().toIntArray()
                if (uids.isEmpty()) emptyMap() else AuthorizationManager.getClientProcesses(uids).groupBy { it.uid }
            }
        expandedProcessUid = null
        temporaryExpiries = expiries
        clockMs = System.currentTimeMillis()
        if (revoked > 0 || isRefresh) version++
        loadedFor = running to version
        loading = false
        refreshing = false
    }

    /** A server round trip per app, so once per loaded list and version, off the main thread. */
    suspend fun deriveGranted(enabled: Boolean) {
        if (!enabled || all.isEmpty()) {
            permanentGrantedNames = emptySet()
            return
        }
        val apps = all
        permanentGrantedNames =
            withContext(Dispatchers.IO) {
                apps
                    .filter {
                        val uid = it.applicationInfo?.uid ?: return@filter false
                        runCatching { AuthorizationManager.granted(uid) }.getOrDefault(false)
                    }
                    .map { it.packageName }
                    .toSet()
            }
    }

    fun refresh() {
        refreshing = true
        refreshKey++
    }

    fun toggleSelected(packageName: String) {
        selected = if (packageName in selected) selected - packageName else selected + packageName
    }

    /** The switch moves with the tap and the read-back settles it. */
    fun setAccessPaused(paused: Boolean) {
        accessPaused = paused
        scope.launch {
            accessPaused =
                withContext(Dispatchers.IO) {
                    val _ = AuthorizationManager.setAccessPaused(paused)
                    AuthorizationManager.accessState()?.policy?.paused
                }
        }
    }

    fun toggleProcesses(uid: Int) {
        expandedProcessUid = if (expandedProcessUid == uid) null else uid
    }

    fun stopProcess(process: ClientProcessInfo) {
        pendingStopProcess = null
        scope.launch {
            val stopped =
                withContext(Dispatchers.IO) { AuthorizationManager.stopClientProcess(process.uid, process.pid) }
            if (!stopped) {
                snackbarHostState.showSnackbar(context.getString(R.string.apps_process_stop_failed))
                return@launch
            }

            val remaining = clientProcessesByUid[process.uid].orEmpty().filterNot { it.pid == process.pid }
            clientProcessesByUid = clientProcessesByUid + (process.uid to remaining)
            if (remaining.none { it.allowed }) expandedProcessUid = null
            version++
        }
    }

    /** Revoking only takes access away; granting asks how long it should last before authenticating. */
    fun updateGrant(pi: PackageInfo, grant: Boolean) {
        if (!grant) {
            val uid = pi.applicationInfo!!.uid
            scope.launch {
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching { AuthorizationManager.revoke(uid) }
                            .onSuccess { TemporaryGrants.clear(context, uid) }
                    }
                if (result.exceptionOrNull() is SecurityException) permissionLimited = true
                version++
            }
            return
        }
        pendingGrant = pi
    }

    fun grantWithLifetime(pi: PackageInfo, lifetime: GrantLifetime) {
        pendingGrant = null
        val host = context as? FragmentActivity ?: return
        val uid = pi.applicationInfo!!.uid
        scope.launch {
            if (!GrantAuthenticator.authenticate(host)) return@launch
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { AuthorizationManager.grant(uid) }
                        .onSuccess { TemporaryGrants.record(context, uid, lifetime) }
                }
            if (result.exceptionOrNull() is SecurityException) permissionLimited = true
            version++
        }
    }

    /** Offers Undo, since a batch is a lot of permission to change by accident; a refused batch gets none. */
    fun applyBatch(grant: Boolean, apps: List<PackageInfo>) {
        scope.launch {
            val host = context as? FragmentActivity ?: return@launch
            if (grant && !GrantAuthenticator.authenticate(host)) return@launch
            val limited = withContext(Dispatchers.IO) { setGrants(apps, grant) }
            if (limited) permissionLimited = true
            version++
            if (limited) return@launch

            val result =
                snackbarHostState.showSnackbar(
                    message =
                        context.resources.getQuantityString(
                            if (grant) R.plurals.app_management_batch_granted
                            else R.plurals.app_management_batch_revoked,
                            apps.size,
                            apps.size,
                        ),
                    actionLabel = context.getString(R.string.action_undo),
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
            if (result != SnackbarResult.ActionPerformed) return@launch
            // Undoing a revoke is a new grant, so it is authenticated too.
            if (!grant && !GrantAuthenticator.authenticate(host)) return@launch
            withContext(Dispatchers.IO) { setGrants(apps, !grant) }
            version++
        }
    }

    /** Whether the server refused any for lack of permission. */
    private fun setGrants(apps: List<PackageInfo>, grant: Boolean): Boolean {
        val succeededUids = mutableListOf<Int>()
        val limited =
            apps
                .map { pi ->
                    val uid = pi.applicationInfo!!.uid
                    runCatching {
                            if (grant) AuthorizationManager.grant(uid) else AuthorizationManager.revoke(uid)
                        }
                        .onSuccess { succeededUids += uid }
                }
                .any { it.exceptionOrNull() is SecurityException }
        TemporaryGrants.clearAll(context, succeededUids)
        return limited
    }
}

/** A temporary grant lives in an attached process, not the saved flags; it still counts as granted. */
private fun oneTimeGrantNames(
    all: List<PackageInfo>,
    clientProcessesByUid: Map<Int, List<ClientProcessInfo>>,
    permanentGrantedNames: Set<String>,
): Set<String> {
    val namesByUid = all.mapNotNull { pi -> pi.applicationInfo?.uid?.let { uid -> uid to pi.packageName } }.toMap()
    return clientProcessesByUid
        .filterValues { processes -> processes.any { it.allowed } }
        .keys
        .mapNotNull { namesByUid[it] }
        .filterNot { it in permanentGrantedNames }
        .toSet()
}

private fun List<PackageInfo>.shownFor(
    query: String,
    order: SortOrder,
    appFilter: AppFilter,
    grantedNames: Set<String>,
    pm: PackageManager,
): List<PackageInfo> {
    val q = query.trim()
    val byFilter =
        when (appFilter) {
            ALL -> this
            GRANTED -> this.filter { it.packageName in grantedNames }
            REVOKED -> this.filter { it.packageName !in grantedNames }
        }
    val filtered =
        if (q.isBlank()) {
            byFilter
        } else {
            byFilter.filter {
                val label = runCatching { it.applicationInfo?.loadLabel(pm)?.toString() ?: "" }.getOrDefault("")
                label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
            }
        }
    return filtered.sortedForDisplay(order) { appLabel(pm, it) }
}

@Composable
fun AppsScreen(
    bottomPadding: Dp,
    active: Boolean = true,
    warmUp: Boolean = false,
    // For the tab badge: only this screen has the list.
    onGrantedCount: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val pm = context.packageManager
    val scope = rememberCoroutineScope()
    // One per screen, so a second batch replaces the first Undo rather than stacking.
    val snackbarHostState = remember { SnackbarHostState() }
    val state = remember { AppsState(context, scope, snackbarHostState) }
    val sort = rememberAppSort("APPS", RECENTLY_INSTALLED)

    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = {
            state.running = it == RUNNING
        }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }

    // Read when on screen, or during the launch warm-up, never mid-swipe.
    LaunchedEffect(state.running, active, warmUp, state.refreshKey, state.version) {
        if (active || warmUp) state.load()
    }
    LaunchedEffect(state.all, state.version, active, warmUp) { state.deriveGranted(enabled = active || warmUp) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!active || state.temporaryExpiries.isEmpty()) return@LifecycleEventEffect
        val now = System.currentTimeMillis()
        state.clockMs = now
        val nearest = state.temporaryExpiries.values.minOrNull() ?: return@LifecycleEventEffect
        if (nearest <= now) state.refresh()
    }
    LaunchedEffect(state.temporaryExpiries, active) {
        if (!active || state.temporaryExpiries.isEmpty()) return@LaunchedEffect
        val nearest = state.temporaryExpiries.values.minOrNull() ?: return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            state.clockMs = now
            val untilExpiry = nearest - now
            if (untilExpiry <= 0L) {
                state.refresh()
                return@LaunchedEffect
            }
            delay(minOf(untilExpiry + EXPIRY_SWEEP_SLACK_MS, COUNTDOWN_TICK_MS))
        }
    }

    val oneTimeNames =
        remember(state.all, state.clientProcessesByUid, state.permanentGrantedNames) {
            oneTimeGrantNames(state.all, state.clientProcessesByUid, state.permanentGrantedNames)
        }
    val grantedNames = state.permanentGrantedNames + oneTimeNames

    LaunchedEffect(grantedNames.size) { onGrantedCount(grantedNames.size) }

    val shown =
        remember(state.all, state.query, sort.order, state.filter, grantedNames) {
            state.all.shownFor(state.query, sort.order, state.filter, grantedNames, pm)
        }

    val listState = rememberLazyListState()

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            AppsTopBar(state, sort, shown, grantedNames)
            AppsFilterAndSearch(state, grantedCount = grantedNames.size)

            RefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = state::refresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.accessPaused?.let { paused ->
                        item(key = "access") { AccessPauseRow(paused, onChange = state::setAccessPaused) }
                    }
                    items(shown, key = { it.rowKey() }) { pi ->
                        AppRow(state, pi, oneTime = pi.packageName in oneTimeNames)
                    }
                }

                if (shown.isEmpty()) {
                    if (state.loading) LoadingMessage() else AppsEmptyState(state)
                }
            }
        }

        // Clears the floating bar the same way the list does.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding + 16.dp),
        )

        ScrollToTopButton(
            listState = listState,
            bottomPadding = bottomPadding,
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }

    AppsDialogs(state, shown)
}

/** Holds back every app at once; their grants are kept for when it is switched off. */
@Composable
private fun AccessPauseRow(paused: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        item {
            SegmentedListItem(
                centerSlots = true,
                leadingContent = {
                    Icon(
                        Icons.Outlined.Block,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                headlineContent = { Text(stringResource(R.string.access_pause)) },
                supportingContent = {
                    Text(
                        stringResource(if (paused) R.string.access_pause_on_summary else R.string.access_pause_summary)
                    )
                },
                switchState = paused,
                onSwitchChange = onChange,
            )
        }
    }
}

@Composable
private fun AppsTopBar(
    state: AppsState,
    sort: AppSortState,
    shown: List<PackageInfo>,
    grantedNames: Set<String>,
) {
    val watch = LocalWatch.current
    val selectAll = { state.selected = shown.map { it.packageName }.toSet() }
    // A temporary grant counts, or Toggle all would grant it permanently rather than take it away.
    val toggleAll: (() -> Unit)? =
        if (shown.isEmpty()) null
        else {
            { state.pendingToggleAll = !shown.all { it.packageName in grantedNames } }
        }
    when {
        state.selectionMode -> AppsSelectionBar(state, selectAll)
        watch -> WatchAppsBar(state, sort, toggleAll, grantedCount = grantedNames.size)
        else -> AppsBar(state, sort, toggleAll)
    }
}

/** Pills on a phone, an overflow on a watch. */
@Composable
private fun AppsSelectionBar(state: AppsState, selectAll: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    SelectionTopBar(
        title = stringResource(R.string.batch_selected_count, state.selected.size),
        onClear = { state.selected = emptySet() },
    ) {
        if (LocalWatch.current) {
            IconMenu(
                icon = Icons.Filled.MoreVert,
                contentDescription = null,
                expanded = menu,
                onExpandedChange = { menu = it },
            ) {
                fun closing(action: () -> Unit): () -> Unit = {
                    action()
                    menu = false
                }
                MenuItem(stringResource(R.string.select_all), onClick = closing(selectAll))
                MenuItem(stringResource(R.string.grant), onClick = closing { state.pendingBatch = true })
                MenuItem(
                    stringResource(R.string.app_management_action_revoke),
                    onClick = closing { state.pendingBatch = false },
                )
            }
        } else {
            PillButtonQuiet(onClick = selectAll) { Text(stringResource(R.string.select_all)) }
            PillButtonQuiet(onClick = { state.pendingBatch = true }) { Text(stringResource(R.string.grant)) }
            PillButtonQuiet(onClick = { state.pendingBatch = false }) {
                Text(stringResource(R.string.app_management_action_revoke))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchAppsBar(state: AppsState, sort: AppSortState, toggleAll: (() -> Unit)?, grantedCount: Int) {
    TopAppBar(
        title = { Text(stringResource(R.string.apps), style = MaterialTheme.typography.titleMedium) },
        windowInsets = watchTopAppBarInsets(),
        actions = {
            IconAction(Icons.Filled.Search, contentDescription = stringResource(R.string.search_apps)) {
                if (state.searchOpen) state.query = ""
                state.searchOpen = !state.searchOpen
            }
            WatchFilterMenu(state, grantedCount)
            WatchMoreMenu(sort, toggleAll)
        },
    )
}

@Composable
private fun WatchFilterMenu(state: AppsState, grantedCount: Int) {
    var menu by remember { mutableStateOf(false) }
    IconMenu(
        icon = Icons.Filled.FilterList,
        contentDescription = stringResource(R.string.apps_filter_title),
        expanded = menu,
        onExpandedChange = { menu = it },
        tint =
            if (state.filter != ALL) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        MenuItem(
            stringResource(R.string.apps_filter_granted) + "  " + grantedCount,
            onClick = {
                state.filter = AppFilter.GRANTED.toggledFrom(state.filter)
                menu = false
            },
        )
        MenuItem(
            stringResource(R.string.apps_filter_revoked) + "  " + (state.all.size - grantedCount),
            onClick = {
                state.filter = AppFilter.REVOKED.toggledFrom(state.filter)
                menu = false
            },
        )
    }
}

@Composable
private fun WatchMoreMenu(sort: AppSortState, toggleAll: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    IconMenu(
        icon = Icons.Filled.MoreVert,
        contentDescription = null,
        expanded = menu,
        onExpandedChange = { menu = it },
    ) {
        if (toggleAll != null) {
            MenuItem(
                stringResource(R.string.app_management_toggle_all),
                onClick = {
                    menu = false
                    toggleAll()
                },
            )
        }
        AppSortMenuItems {
            sort.order = it
            menu = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsBar(state: AppsState, sort: AppSortState, toggleAll: (() -> Unit)?) {
    TopAppBar(
        title = { Text(stringResource(R.string.apps)) },
        windowInsets = watchTopAppBarInsets(),
        actions = {
            if (toggleAll != null) {
                PillButtonQuiet(onClick = toggleAll) { Text(stringResource(R.string.app_management_toggle_all)) }
            }
            TelevisionRefreshButton(state.refreshing, state::refresh)
            AppSortMenu(onSortOrderChange = { sort.order = it })
        },
    )
}

/** Filter first, search within it: the search box alone cannot say "only what is granted". */
@Composable
private fun AppsFilterAndSearch(state: AppsState, grantedCount: Int) {
    if (!LocalWatch.current) {
        FilterRow {
            AppFilterChip(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.apps_filter_granted),
                count = grantedCount,
                selected = state.filter == GRANTED,
                onClick = { state.filter = AppFilter.GRANTED.toggledFrom(state.filter) },
            )
            AppFilterChip(
                modifier = Modifier.weight(1f),
                label = stringResource(R.string.apps_filter_revoked),
                count = state.all.size - grantedCount,
                selected = state.filter == REVOKED,
                onClick = { state.filter = AppFilter.REVOKED.toggledFrom(state.filter) },
            )
        }
    }
    ListSearch(
        query = state.query,
        onQueryChange = { state.query = it },
        hint = stringResource(R.string.search_apps),
        watchOpen = state.searchOpen,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppRow(state: AppsState, pi: PackageInfo, oneTime: Boolean) {
    val pm = LocalContext.current.packageManager
    val uid = pi.applicationInfo!!.uid
    val permanentGranted =
        remember(pi.packageName, state.version) {
            runCatching { AuthorizationManager.granted(uid) }.getOrDefault(false)
        }
    // On for either kind of access, so turning it off revokes a temporary grant too.
    val granted = permanentGranted || oneTime
    val selectionMode = state.selectionMode
    val isSelected = pi.packageName in state.selected
    val processes = state.clientProcessesByUid[uid].orEmpty().filter { it.allowed }
    val expanded = state.expandedProcessUid == uid

    SegmentedCard(
        color =
            if (selectionMode && isSelected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column {
            ListItem(
                modifier =
                    Modifier.combinedClickable(
                        onClick = {
                            if (selectionMode) state.toggleSelected(pi.packageName) else state.updateGrant(pi, !granted)
                        },
                        onLongClick = { state.toggleSelected(pi.packageName) },
                    ),
                leadingContent = { AppIcon(pi) },
                headlineContent = {
                    Text(runCatching { pi.applicationInfo!!.loadLabel(pm).toString() }.getOrDefault(pi.packageName))
                },
                supportingContent = {
                    AppRowLine(pi.packageLine()) {
                        if (!selectionMode && processes.isNotEmpty()) {
                            ProcessCountChip(
                                count = processes.size,
                                expanded = expanded,
                                onClick = { state.toggleProcesses(uid) },
                            )
                        }
                        AppStatusChips(
                            pi,
                            hidden = false,
                            oneTime = oneTime,
                            temporaryLabel = temporaryRemainingLabel(state, uid, permanentGranted),
                        )
                        if (selectionMode) {
                            Checkbox(checked = isSelected, onCheckedChange = null)
                        } else {
                            ExpressiveSwitch(
                                checked = granted,
                                onCheckedChange = { checked -> state.updateGrant(pi, checked) },
                            )
                        }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            if (expanded && processes.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                processes.forEach { process ->
                    ClientProcessRow(process = process, onStop = { state.pendingStopProcess = process })
                }
            }
        }
    }
}

@Composable
private fun AppsEmptyState(state: AppsState) {
    val context = LocalContext.current
    if (state.running) {
        EmptyMessage(
            stringResource(
                when {
                    state.query.isNotBlank() -> R.string.apps_no_match
                    state.filter != ALL -> R.string.apps_filter_empty
                    else -> R.string.apps_empty
                }
            )
        )
        return
    }
    CenteredMessage {
        Text(
            text = stringResource(R.string.apps_needs_shizuku),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Button(
            modifier = Modifier.padding(top = 12.dp),
            onClick = {
                ShizukuReceiverStarter.start(context, userInitiated = true, trigger = APPS_SCREEN)
            },
        ) {
            Text(stringResource(R.string.start))
        }
    }
}

@Composable
private fun AppsDialogs(state: AppsState, shown: List<PackageInfo>) {
    if (state.permissionLimited) {
        PermissionLimitedDialog(onDismiss = { state.permissionLimited = false })
    }

    state.pendingToggleAll?.let { grant ->
        BatchDialog(
            grant = grant,
            message = pluralStringResource(R.plurals.app_management_toggle_all_message, shown.size, shown.size),
            onDismiss = { state.pendingToggleAll = null },
            onConfirm = {
                val target = shown.toList()
                state.pendingToggleAll = null
                state.applyBatch(grant, target)
            },
        )
    }

    state.pendingBatch?.let { grant ->
        BatchDialog(
            grant = grant,
            message =
                pluralStringResource(R.plurals.app_management_batch_message, state.selected.size, state.selected.size),
            onDismiss = { state.pendingBatch = null },
            onConfirm = {
                val target = state.all.filter { it.packageName in state.selected }
                state.pendingBatch = null
                state.selected = emptySet()
                state.applyBatch(grant, target)
            },
        )
    }

    state.pendingGrant?.let { pi -> GrantDurationDialog(state, pi) }

    state.pendingStopProcess?.let { process -> StopProcessDialog(state, process) }
}

@Composable
private fun PermissionLimitedDialog(onDismiss: () -> Unit) {
    val adbUrl = runCatching { Helps.ADB.get() }.getOrNull().orEmpty()
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_management_dialog_adb_is_limited_title)) },
        text = {
            // The string's link is in markup Compose does not parse, so the address is printed under it.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.app_management_dialog_adb_is_limited_message, adbUrl).stripHtmlTags())
                if (adbUrl.isNotEmpty()) {
                    Text(
                        adbUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = { PillButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
    )
}

@Composable
private fun BatchDialog(grant: Boolean, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ConfirmDialog(
        title = stringResource(if (grant) R.string.grant_permission else R.string.revoke_permission),
        message = message,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

@Composable
private fun StopProcessDialog(state: AppsState, process: ClientProcessInfo) {
    val pm = LocalContext.current.packageManager
    val label =
        state.all
            .firstOrNull { it.applicationInfo?.uid == process.uid }
            ?.let { runCatching { it.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull() }
            ?: process.packageName.ifBlank { "uid ${process.uid}" }
    ConfirmDialog(
        title = stringResource(R.string.apps_process_stop_title),
        message = stringResource(R.string.apps_process_stop_message, process.pid, label),
        onDismiss = { state.pendingStopProcess = null },
        onConfirm = { state.stopProcess(process) },
        confirmLabel = stringResource(R.string.apps_process_stop),
    )
}

private const val EXPIRY_SWEEP_SLACK_MS = 1_000L
private const val COUNTDOWN_TICK_MS = 60_000L

@Composable
private fun temporaryRemainingLabel(state: AppsState, uid: Int, permanentGranted: Boolean): String? {
    if (!permanentGranted) return null
    val expiry = state.temporaryExpiries[uid] ?: return null
    return when (val left = remainingTime(expiry, state.clockMs)) {
        null -> null
        is RemainingTime.Minutes -> stringResource(R.string.apps_status_temporary_minutes, left.value)
        is RemainingTime.Hours -> stringResource(R.string.apps_status_temporary_hours, left.value)
    }
}

@Composable
private fun GrantDurationDialog(state: AppsState, pi: PackageInfo) {
    var customOpen by remember { mutableStateOf(false) }
    var rawAmount by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(GrantDurationUnit.MINUTES) }

    if (!customOpen) {
        AppAlertDialog(
            onDismissRequest = { state.pendingGrant = null },
            title = { Text(stringResource(R.string.grant_duration_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(
                        onClick = { state.grantWithLifetime(pi, GrantLifetime.Permanent) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.grant_dialog_button_allow_always))
                    }
                    TemporaryGrantPreset.entries.forEach { preset ->
                        PillButtonQuiet(
                            onClick = { state.grantWithLifetime(pi, preset.lifetime) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(preset.labelRes()))
                        }
                    }
                    PillButtonQuiet(
                        onClick = { customOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.grant_duration_custom))
                    }
                }
            },
            confirmButton = {
                PillButtonQuiet(onClick = { state.pendingGrant = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
        return
    }

    val parsed = parseCustomGrantLifetime(rawAmount, unit)
    AppAlertDialog(
        onDismissRequest = { state.pendingGrant = null },
        title = { Text(stringResource(R.string.grant_duration_custom_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = rawAmount,
                    onValueChange = { value -> rawAmount = value.filter(Char::isDigit) },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.grant_duration_custom_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GrantDurationUnit.entries.forEach { candidate ->
                        FilterChip(
                            selected = unit == candidate,
                            onClick = { unit = candidate },
                            label = { Text(stringResource(candidate.labelRes())) },
                        )
                    }
                }
            }
        },
        dismissButton = {
            PillButtonQuiet(onClick = { customOpen = false }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
        confirmButton = {
            PillButton(
                onClick = { parsed?.let { state.grantWithLifetime(pi, it) } },
                enabled = parsed != null,
            ) {
                Text(stringResource(R.string.allow))
            }
        },
    )
}
