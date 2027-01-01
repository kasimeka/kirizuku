package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AskedServer
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.ClientProcessInfo
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.authorization.GrantLifetime
import moe.shizuku.manager.authorization.HeldAccess
import moe.shizuku.manager.authorization.RemainingTime
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.authorization.TemporaryGrantPreset
import moe.shizuku.manager.authorization.TemporaryGrants
import moe.shizuku.manager.authorization.changedBy
import moe.shizuku.manager.authorization.confirmed
import moe.shizuku.manager.authorization.disableOverlayProtection
import moe.shizuku.manager.authorization.enableOverlayProtection
import moe.shizuku.manager.authorization.findActivity
import moe.shizuku.manager.authorization.giveTo
import moe.shizuku.manager.authorization.heldAccess
import moe.shizuku.manager.authorization.labelRes
import moe.shizuku.manager.authorization.packagesByUid
import moe.shizuku.manager.authorization.remainingTime
import moe.shizuku.manager.authorization.showGrantUntilPicker
import moe.shizuku.manager.authorization.undoBatch
import moe.shizuku.manager.authorization.undone
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.AppStatusChips
import moe.shizuku.manager.ui.component.BarRefresh
import moe.shizuku.manager.ui.component.BarSearchToggle
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.CenteredMessage
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ProcessCountChip
import moe.shizuku.manager.ui.component.RefreshBox
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.ui.filter.FilterButton
import moe.shizuku.manager.ui.filter.FilterPills
import moe.shizuku.manager.ui.filter.FilterSheet
import moe.shizuku.manager.ui.filter.ListFilter
import moe.shizuku.manager.ui.filter.ListFilterState
import moe.shizuku.manager.ui.filter.rememberListFilter
import moe.shizuku.manager.ui.filter.stateField
import moe.shizuku.manager.ui.selection.SelectionAction
import moe.shizuku.manager.ui.selection.SelectionActions
import moe.shizuku.manager.ui.selection.SelectionCard
import moe.shizuku.manager.ui.selection.SelectionState
import moe.shizuku.manager.ui.selection.SelectionTopBar
import moe.shizuku.manager.ui.selection.selectionClicks
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.ui.PackageChangesEffect
import moe.shizuku.manager.users.ui.ownUserDefault
import moe.shizuku.manager.users.ui.rememberUserField
import moe.shizuku.manager.users.ui.rowKey
import moe.shizuku.manager.users.userPackage
import moe.shizuku.manager.users.userPackageOrOwn
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.PowerLevel

@Stable
private class AppsState(
    private val context: Context,
    private val scope: CoroutineScope,
    val snackbarHostState: SnackbarHostState,
) {
    var all by mutableStateOf<List<PackageInfo>>(emptyList())
    var query by mutableStateOf("")

    /** By uid: a row is one app in one user. */
    val selection = SelectionState<Int>()
    var version by mutableIntStateOf(0)
    var searchOpen by mutableStateOf(false)
    var pendingBatch by mutableStateOf<PendingBatch?>(null)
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
    var pendingGrant by mutableStateOf<PendingGrant?>(null)
    var temporaryExpiries by mutableStateOf<Map<Int, Long>>(emptyMap())
    var clockMs by mutableLongStateOf(System.currentTimeMillis())

    private var loadedFor: Triple<Boolean, Int, Set<Int>?>? = null
    var permanentGrantedUids by mutableStateOf(emptySet<Int>())

    /** The level that the server does not run at, shown where root is in use; the switches are for the other one. */
    var otherLevel by mutableStateOf<PowerLevel?>(null)
    var otherAllowedUids by mutableStateOf(emptySet<Int>())
    private var mayGetRoot by mutableStateOf(emptySet<UserPackage>())

    val runsAsRoot: Boolean
        get() = otherLevel == PowerLevel.ADB

    suspend fun load() {
        val isRefresh = refreshing
        val accessState = withContext(Dispatchers.IO) { AuthorizationManager.accessState() }
        val servedUsers = servedUserIds(accessState)
        accessPaused = accessState?.policy?.paused
        // A pull or user-policy change re-reads; everything else reads once per version.
        if (!isRefresh && loadedFor == Triple(running, version, servedUsers)) return

        loading = true
        val expiries = withContext(Dispatchers.IO) { TemporaryGrants.expiries().orEmpty() }
        val loaded =
            withContext(Dispatchers.IO) {
                // For the names on the rows and the User filter, both of which draw from Users.known.
                val _ = Users.allOrNull()
                runCatching { AuthorizationManager.getPackages(exclude = listOf(context.packageName)) }
                    .getOrDefault(emptyList())
                    .let { filterByServedUsers(it, servedUsers) }
            }
        val known = withContext(Dispatchers.IO) { confirmedByAndroid(loaded) }
        mayGetRoot = known.keys
        all = loaded.map { known[it.userPackage()] ?: it }
        val loadedUids = loaded.mapNotNull { it.applicationInfo?.uid }.toSet()
        selection.retain(loadedUids)
        clientProcessesByUid =
            withContext(Dispatchers.IO) {
                val uids = loadedUids.toIntArray()
                if (uids.isEmpty()) emptyMap() else AuthorizationManager.getClientProcesses(uids).groupBy { it.uid }
            }
        expandedProcessUid = null
        temporaryExpiries = expiries
        clockMs = System.currentTimeMillis()
        if (isRefresh) version++
        loadedFor = Triple(running, version, servedUsers)
        loading = false
        refreshing = false
    }

    /** Blocking. */
    private fun confirmedByAndroid(listed: List<PackageInfo>): Map<UserPackage, PackageInfo> =
        confirmed(listed, RootGrants.hasRootServer()) {
                InstalledPackages.local(context, it, PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS)
            }
            .mapNotNull { info -> info.userPackage()?.let { it to info } }
            .toMap()

    /** Root can be taken from any app, and be given only to one that is surely the app its row names. */
    fun isOtherLevelShown(pi: PackageInfo): Boolean =
        otherLevel == PowerLevel.ADB ||
            (otherLevel != null && (pi.applicationInfo?.uid in otherAllowedUids || pi.userPackage() in mayGetRoot))

    /** A server round trip per app, so once per loaded list and version, off the main thread. */
    suspend fun deriveGranted(enabled: Boolean) {
        if (all.isEmpty()) permanentGrantedUids = emptySet()
        if (!enabled || all.isEmpty()) return
        val apps = all
        permanentGrantedUids =
            withContext(Dispatchers.IO) {
                apps
                    .mapNotNull { it.applicationInfo?.uid }
                    .filter { uid -> runCatching { AuthorizationManager.granted(uid) }.getOrDefault(false) }
                    .toSet()
            }
        deriveOtherLevel(apps)
    }

    private suspend fun deriveOtherLevel(apps: List<PackageInfo>) {
        val (level, allowed) = withContext(Dispatchers.IO) { readOtherLevel(apps) }
        otherLevel = level
        otherAllowedUids = allowed
    }

    /** Blocking. */
    private fun readOtherLevel(apps: List<PackageInfo>): Pair<PowerLevel?, Set<Int>> {
        val runsAsRoot = liveServerKind() == ROOT
        val other = if (runsAsRoot) PowerLevel.ADB else PowerLevel.ROOT
        val allowed = AuthorizationManager.allowedAt(other, apps)
        val usesRoot = runsAsRoot || allowed.isNotEmpty() || ShizukuSettings.getRootWorked()
        return other.takeIf { usesRoot } to allowed
    }

    /** Blocking. */
    private fun setOther(level: PowerLevel, uid: Int, allowed: Boolean) =
        AuthorizationManager.setAllowedAt(level, uid, all.packagesByUid()[uid].orEmpty(), allowed)

    fun changeOther(uid: Int, allowed: Boolean) {
        val level = otherLevel ?: return
        scope.launch {
            val host = context as? ComponentActivity ?: return@launch
            if (allowed && !GrantAuthenticator.authenticate(host)) return@launch
            withContext(Dispatchers.IO) { setOther(level, uid, allowed) }
            version++
        }
    }

    fun refresh() {
        refreshing = true
        refreshKey++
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
                val result = withContext(Dispatchers.IO) { runCatching { AuthorizationManager.revoke(uid) } }
                if (result.exceptionOrNull() is SecurityException) permissionLimited = true
                // The list is read again an app at a time; the switch does not wait for that.
                if (result.isSuccess) permanentGrantedUids = permanentGrantedUids - uid
                version++
            }
            return
        }
        scope.launch { pendingGrant = PendingGrant(pi, withContext(Dispatchers.IO) { AskedServer.now() }) }
    }

    fun askBatch(grant: Boolean) {
        scope.launch { pendingBatch = PendingBatch(grant, withContext(Dispatchers.IO) { AskedServer.now() }) }
    }

    /** Whether an answer may still be carried out; says so when not. */
    private suspend fun isStillThere(asked: AskedServer): Boolean {
        if (asked.isStillThere()) return true
        version++
        val _ = snackbarHostState.showSnackbar(context.getString(R.string.apps_server_changed))
        return false
    }

    fun grantWithLifetime(asked: PendingGrant, lifetime: GrantLifetime) {
        pendingGrant = null
        val host = context as? ComponentActivity ?: return
        val uid = asked.app.applicationInfo!!.uid
        scope.launch {
            if (!GrantAuthenticator.authenticate(host) || !isStillThere(asked.server)) return@launch
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        when (lifetime) {
                            GrantLifetime.Permanent -> AuthorizationManager.grant(uid)
                            is GrantLifetime.Timed -> {
                                val _ = TemporaryGrants.grant(uid, lifetime, prompt = null)
                            }
                        }
                    }
                }
            if (result.exceptionOrNull() is SecurityException) permissionLimited = true
            if (result.isSuccess && lifetime == GrantLifetime.Permanent)
                permanentGrantedUids = permanentGrantedUids + uid
            version++
        }
    }

    /** Offers Undo, since a batch is a lot of permission to change by accident; a refused batch gets none. */
    fun applyBatch(batch: PendingBatch, apps: List<PackageInfo>) {
        val (grant, server) = batch
        scope.launch {
            val host = context as? ComponentActivity ?: return@launch
            if (grant && !GrantAuthenticator.authenticate(host)) return@launch
            if (!isStillThere(server)) return@launch
            val uids = apps.map { it.applicationInfo!!.uid }
            val (other, otherBefore) = withContext(Dispatchers.IO) { readOtherLevel(apps) }
            val (before, limited) =
                withContext(Dispatchers.IO) {
                    val before = heldAccess(uids).changedBy(grant)
                    val wanted = if (grant) HeldAccess.Permanent else HeldAccess.None
                    before.undone() to setAccess(before.mapValues { wanted })
                }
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
            if (before.values.any { it != HeldAccess.None } && !GrantAuthenticator.authenticate(host)) return@launch
            if (!isStillThere(server)) return@launch
            withContext(Dispatchers.IO) {
                undoBatch(before, { uid -> if (other != null) setOther(other, uid, uid in otherBefore) }) {
                    val _ = setAccess(it)
                }
            }
            version++
        }
    }

    /** Whether the server refused any for lack of permission. */
    private fun setAccess(wanted: Map<Int, HeldAccess>): Boolean =
        wanted
            .map { (uid, access) -> runCatching { access.giveTo(uid) } }
            .any { it.exceptionOrNull() is SecurityException }
}

/** Whether to allow [app], asked of [server]. */
internal data class PendingGrant(val app: PackageInfo, val server: AskedServer)

/** Whether to allow all that are ticked, or to take the permission away. */
internal data class PendingBatch(val grant: Boolean, val server: AskedServer)

/** Null when the server's user policy is unavailable (keep all listed packages rather than hiding everything). */
internal fun servedUserIds(accessState: AccessState?): Set<Int>? {
    if (accessState == null || accessState.users.isEmpty()) return null
    return accessState.users.filter { accessState.policy.serves(it.kind) }.map { it.id }.toSet()
}

internal fun filterByServedUsers(apps: List<PackageInfo>, servedUsers: Set<Int>?): List<PackageInfo> {
    if (servedUsers == null) return apps
    return apps.filter { pi ->
        val uid = pi.applicationInfo?.uid ?: return@filter false
        UserHandleCompat.getUserId(uid) in servedUsers
    }
}

/** A temporary grant lives in an attached process, not the saved flags; it still counts as granted. */
internal fun oneTimeGrantUids(
    clientProcessesByUid: Map<Int, List<ClientProcessInfo>>,
    permanentGrantedUids: Set<Int>,
): Set<Int> =
    clientProcessesByUid
        .filterValues { processes -> processes.any { it.allowed } }
        .keys
        .filterNot { it in permanentGrantedUids }
        .toSet()

private fun List<PackageInfo>.shownFor(
    query: String,
    order: SortOrder,
    filter: ListFilterState<PackageInfo>,
    pm: PackageManager,
): List<PackageInfo> {
    val q = query.trim()
    val byFilter = filter(filter::matches)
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
    // Read on the next showing when off screen, as any other change of version is.
    PackageChangesEffect { state.version++ }
    TemporaryGrantExpiry(state, active)

    val oneTimeUids =
        remember(state.clientProcessesByUid, state.permanentGrantedUids) {
            oneTimeGrantUids(state.clientProcessesByUid, state.permanentGrantedUids)
        }
    val grantedUids = state.permanentGrantedUids + oneTimeUids

    LaunchedEffect(grantedUids.size) { onGrantedCount(grantedUids.size) }

    val rowUsers = remember(state.all) { state.all.mapTo(HashSet()) { it.userPackageOrOwn().user } }
    val filter =
        rememberListFilter(
            "APPS",
            listOf(
                rememberUserField(rowUsers) { pi: PackageInfo -> pi.userPackageOrOwn().user },
                stateField(R.string.apps_filter_revoked, R.string.apps_filter_granted) { pi: PackageInfo ->
                    pi.applicationInfo?.uid in grantedUids
                },
            ),
            defaults = ownUserDefault(),
        )

    val shown =
        remember(state.all, state.query, sort.order, filter.value, grantedUids) {
            state.all.shownFor(state.query, sort.order, filter, pm)
        }

    val listState = rememberLazyListState()

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            AppsTopBar(state, sort, filter, shown.mapNotNull { it.applicationInfo?.uid })
            FilterPills(filter)
            ListSearch(
                query = state.query,
                onQueryChange = { state.query = it },
                hint = stringResource(R.string.search_apps),
                watchOpen = state.searchOpen,
            )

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
                        AppRow(state, pi, oneTime = pi.applicationInfo?.uid in oneTimeUids)
                    }
                }

                if (shown.isEmpty()) {
                    if (state.loading) LoadingMessage() else AppsEmptyState(state, filter.value)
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
    FilterSheet(filter, state.all)
}

/** Ticks the timed grants' countdowns while on screen, and reloads once the nearest one has run out. */
@Composable
private fun TemporaryGrantExpiry(state: AppsState, active: Boolean) {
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
    filter: ListFilterState<PackageInfo>,
    shown: List<Int>,
) {
    if (state.selection.active) {
        AppsSelectionBar(state, shown)
    } else {
        ScreenTopBar(
            BarTitle.Text(stringResource(R.string.apps)),
            refresh = BarRefresh(state.refreshing, state::refresh),
            watchSearch =
                BarSearchToggle(
                    open = state.searchOpen,
                    onOpenChange = {
                        state.searchOpen = it
                        if (!it) state.query = ""
                    },
                    contentDescription = stringResource(R.string.search_apps),
                ),
            filter = { FilterButton(filter) },
            display = { AppDisplayButton(sort) },
        )
    }
}

@Composable
private fun AppsSelectionBar(state: AppsState, shown: List<Int>) {
    val count = state.selection.targets(shown).size
    SelectionTopBar(state.selection, shown) {
        SelectionActions(
            count,
            SelectionAction(stringResource(R.string.grant), enabled = count > 0) { state.askBatch(grant = true) },
            SelectionAction(stringResource(R.string.app_management_action_revoke), enabled = count > 0) {
                state.askBatch(grant = false)
            },
        )
    }
}

@Composable
private fun AppRow(state: AppsState, pi: PackageInfo, oneTime: Boolean) {
    val pm = LocalContext.current.packageManager
    val uid = pi.applicationInfo!!.uid
    val permanentGranted = uid in state.permanentGrantedUids
    // On for either kind of access, so turning it off revokes a temporary grant too.
    val granted = permanentGranted || oneTime
    val selectionMode = state.selection.active
    val isSelected = state.selection.isSelected(uid)
    val processes = state.clientProcessesByUid[uid].orEmpty().filter { it.allowed }
    val expanded = state.expandedProcessUid == uid

    SelectionCard(isSelected) {
        Column {
            ListItem(
                modifier = Modifier.selectionClicks(state.selection, uid) { state.updateGrant(pi, !granted) },
                leadingContent = { AppIcon(pi) },
                content = {
                    Text(runCatching { pi.applicationInfo!!.loadLabel(pm).toString() }.getOrDefault(pi.packageName))
                },
                supportingContent = {
                    AppRowLine(pi.packageName) {
                        if (!selectionMode && processes.isNotEmpty()) {
                            ProcessCountChip(
                                count = processes.size,
                                expanded = expanded,
                                onClick = { state.toggleProcesses(uid) },
                            )
                        }
                        if (granted && state.runsAsRoot) {
                            StatusChip(stringResource(R.string.transport_root), emphasis = ChipEmphasis.WARN)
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
            val otherLevel = state.otherLevel.takeIf { !selectionMode && state.isOtherLevelShown(pi) }
            val otherAllowed = uid in state.otherAllowedUids
            val isDecided = granted || otherAllowed
            if (otherLevel != null && isDecided) {
                OtherLevelRow(otherLevel, otherAllowed) { state.changeOther(uid, it) }
            }
            if (expanded && processes.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                processes.forEach { process ->
                    ClientProcessRow(process = process, onStop = { state.pendingStopProcess = process })
                }
            }
        }
    }
}

/** What an app may do when Shizuku runs the other way than it does now. */
@Composable
private fun OtherLevelRow(level: PowerLevel, allowed: Boolean, onChange: (Boolean) -> Unit) {
    val (title, summary) =
        when (level) {
            PowerLevel.ROOT -> R.string.level_root to R.string.level_root_summary
            PowerLevel.ADB -> R.string.level_adb to R.string.level_adb_summary
        }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ListItem(
        modifier = Modifier.toggleable(value = allowed, role = Role.Switch, onValueChange = onChange),
        content = { Text(stringResource(title), style = MaterialTheme.typography.bodyMedium) },
        supportingContent = { Text(stringResource(summary)) },
        trailingContent = { ExpressiveSwitch(checked = allowed, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun AppsEmptyState(state: AppsState, filter: ListFilter) {
    val context = LocalContext.current
    if (state.running) {
        EmptyMessage(
            stringResource(
                when {
                    state.query.isNotBlank() -> R.string.apps_no_match
                    filter.clauses.isNotEmpty() -> R.string.apps_filter_empty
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

    state.pendingBatch?.let { batch ->
        val targets = state.selection.targets(shown.mapNotNull { it.applicationInfo?.uid }).toSet()
        BatchDialog(
            batch = batch,
            message = pluralStringResource(R.plurals.app_management_batch_message, targets.size, targets.size),
            onDismiss = { state.pendingBatch = null },
            onConfirm = {
                val target = shown.filter { it.applicationInfo?.uid in targets }
                state.pendingBatch = null
                state.selection.clear()
                state.applyBatch(batch, target)
            },
        )
    }

    state.pendingGrant?.let { asked -> GrantDurationDialog(state, asked) }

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
private fun BatchDialog(batch: PendingBatch, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val title =
        when {
            !batch.grant -> R.string.revoke_permission
            batch.server.level == PowerLevel.ROOT -> R.string.grant_permission_root
            else -> R.string.grant_permission
        }
    ConfirmDialog(
        title = stringResource(title),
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
        is RemainingTime.Days -> stringResource(R.string.apps_status_temporary_days, left.value)
    }
}

@Composable
private fun GrantDurationDialog(state: AppsState, asked: PendingGrant) {
    val context = LocalContext.current
    DisposableEffect(context) {
        val activityWindow = context.findActivity()?.window
        activityWindow?.enableOverlayProtection()
        onDispose { activityWindow?.disableOverlayProtection() }
    }
    AppAlertDialog(
        onDismissRequest = { state.pendingGrant = null },
        title = {
            val dialogView = LocalView.current
            DisposableEffect(dialogView) {
                (dialogView.parent as? DialogWindowProvider)?.window?.enableOverlayProtection()
                onDispose {}
            }
            Text(
                stringResource(
                    if (asked.server.level == PowerLevel.ROOT) R.string.grant_duration_title_root
                    else R.string.grant_duration_title
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    onClick = { state.grantWithLifetime(asked, GrantLifetime.Permanent) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.grant_duration_always))
                }
                TemporaryGrantPreset.entries.forEach { preset ->
                    PillButtonQuiet(
                        onClick = { state.grantWithLifetime(asked, preset.lifetime) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(preset.labelRes()))
                    }
                }
                PillButtonQuiet(
                    onClick = {
                        state.pendingGrant = null
                        showGrantUntilPicker(context) { lifetime -> state.grantWithLifetime(asked, lifetime) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.grant_duration_until))
                }
            }
        },
        confirmButton = {
            PillButtonQuiet(onClick = { state.pendingGrant = null }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
