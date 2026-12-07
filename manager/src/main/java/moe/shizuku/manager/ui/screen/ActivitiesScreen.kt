package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.Activities
import moe.shizuku.manager.manage.ActivityFavorites
import moe.shizuku.manager.manage.InstalledPackages
import moe.shizuku.manager.ui.component.ActivityStatusLabels
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IntentDraft
import moe.shizuku.manager.ui.component.IntentForm
import moe.shizuku.manager.ui.component.IntentOperation
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.Note
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SearchToggleButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.statusChipMinWidth
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch
import rikka.core.util.ClipboardUtils

private enum class ActivitiesTab {
    LIST,
    BUILDER,
}

/** The note to show, or null when the start went through. */
@StringRes
internal fun Activities.Outcome.problem(@StringRes refused: Int): Int? =
    when (this) {
        Activities.Outcome.STARTED,
        Activities.Outcome.ELEVATED -> null
        Activities.Outcome.NO_SHELL -> R.string.activities_needs_shizuku
        Activities.Outcome.REFUSED -> refused
    }

@Stable
private class ActivitiesState(
    private val context: Context,
    private val scope: CoroutineScope,
    tabState: MutableState<ActivitiesTab>,
) {
    var apps by mutableStateOf<List<PackageInfo>>(emptyList())
    var chosen by mutableStateOf<String?>(null)
    var activities by mutableStateOf<List<Activities.Activity>>(emptyList())
    var loading by mutableStateOf(true)
    var activitiesLoading by mutableStateOf(false)
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var message by mutableStateOf<Int?>(null)
    val saved = SavedActivities(scope)
    var details by mutableStateOf<Activities.Activity?>(null)
    var version by mutableIntStateOf(0)

    var tab by tabState
    val draft = IntentDraft()

    // The builder has sent the list out as its component picker.
    var picking by mutableStateOf(false)

    suspend fun loadApps() {
        loading = true
        apps =
            withContext(Dispatchers.IO) {
                InstalledPackages.all(context, PackageManager.GET_ACTIVITIES).filter { !it.activities.isNullOrEmpty() }
            }
        loading = false
    }

    suspend fun loadActivities(packageName: String) {
        activitiesLoading = true
        message = null
        activities = withContext(Dispatchers.IO) { Activities.of(context, packageName) }
        activitiesLoading = false
    }

    fun choose(packageName: String) {
        query = ""
        message = null
        chosen = packageName
    }

    fun leaveApp() {
        chosen = null
        query = ""
        message = null
    }

    fun backToBuilder() {
        picking = false
        tab = ActivitiesTab.BUILDER
    }

    fun pick() {
        picking = true
        tab = ActivitiesTab.LIST
    }

    fun prefill(activity: Activities.Activity) {
        draft.prefill(activity.packageName, activity.name)
        backToBuilder()
    }

    fun send() {
        if (!draft.sendable()) {
            draft.message = R.string.intent_nothing
            return
        }
        val intent = draft.build()
        val broadcast = draft.operation == IntentOperation.BROADCAST
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    if (broadcast) Activities.broadcast(context, intent) else Activities.launch(context, intent)
                }
            draft.message =
                outcome.problem(if (broadcast) R.string.intent_broadcast_refused else R.string.intent_refused)
        }
    }

    fun start(activity: Activities.Activity) {
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { Activities.launch(context, activity) }
            message = outcome.problem(R.string.activities_refused)
        }
    }

    /** Read back first: whether it is exported, which decides how it starts, is in the manifest, not the record. */
    fun startSaved(entry: ActivityFavorites.Saved) {
        scope.launch {
            val activity = withContext(Dispatchers.IO) { Activities.one(context, entry.packageName, entry.name) }

            if (activity != null && picking) {
                prefill(activity)
                return@launch
            }

            val text =
                if (activity == null) {
                    R.string.activities_gone
                } else {
                    withContext(Dispatchers.IO) { Activities.launch(context, activity) }
                        .problem(R.string.activities_refused)
                }

            // A toast: the apps list has no note row for an answer.
            text?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
    }
}

@Stable
private class SavedActivities(private val scope: CoroutineScope) {
    var list by mutableStateOf<List<ActivityFavorites.Saved>>(emptyList())
        private set

    suspend fun load() {
        list = withContext(Dispatchers.IO) { ActivityFavorites.all() }
    }

    fun toggle(activity: Activities.Activity) {
        scope.launch { list = withContext(Dispatchers.IO) { ActivityFavorites.toggle(activity) } }
    }

    fun remove(entry: ActivityFavorites.Saved) {
        scope.launch { list = withContext(Dispatchers.IO) { ActivityFavorites.remove(entry.packageName, entry.name) } }
    }
}

private suspend fun lookUpTargets(context: Context, draft: IntentDraft) {
    val intent = if (draft.sendable()) draft.build() else null
    val broadcast = draft.operation == IntentOperation.BROADCAST
    draft.targets =
        if (intent == null) emptyList()
        else withContext(Dispatchers.IO) { Activities.targets(context, intent, broadcast) }
}

private fun copyName(context: Context, text: String) {
    if (ClipboardUtils.put(context, text)) {
        Toast.makeText(context, R.string.activities_copied, Toast.LENGTH_SHORT).show()
    }
}

private fun <T> List<T>.matching(query: String, fields: (T) -> List<String>): List<T> {
    val trimmed = query.trim()
    return if (trimmed.isBlank()) this
    else filter { item -> fields(item).any { it.contains(trimmed, ignoreCase = true) } }
}

private fun List<PackageInfo>.sortedMatching(query: String, pm: PackageManager): List<PackageInfo> {
    val trimmed = query.trim()
    val filtered =
        if (trimmed.isBlank()) {
            this
        } else {
            this.filter {
                appLabel(pm, it).contains(trimmed, ignoreCase = true) ||
                    it.packageName.contains(trimmed, ignoreCase = true)
            }
        }
    return filtered.sortedBy { appLabel(pm, it).lowercase() }
}

/** Apps, then one app's activities; "not exported" ones, which cannot be started the ordinary way, are the point. */
@Composable
fun ActivitiesScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tabState = rememberSaveable { mutableStateOf(ActivitiesTab.LIST) }
    val state = remember { ActivitiesState(context, scope, tabState) }

    LaunchedEffect(state.version) { state.loadApps() }
    LaunchedEffect(state.chosen) { state.chosen?.let { state.loadActivities(it) } }

    // Re-read on returning to the apps list, where a star toggled inside an app shows.
    LaunchedEffect(state.chosen == null) { if (state.chosen == null) state.saved.load() }

    LaunchedEffect(state.draft.lookupKey()) { lookUpTargets(context, state.draft) }

    // Back leaves an app's activities, or returns a picker to the form, before it leaves the screen.
    BackHandler(enabled = state.tab == ActivitiesTab.LIST && (state.chosen != null || state.picking)) {
        if (state.picking) state.backToBuilder() else state.leaveApp()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ActivitiesTopBar(state, onBack)

        PrimaryTabRow(selectedTabIndex = state.tab.ordinal) {
            Tab(
                selected = state.tab == ActivitiesTab.LIST,
                onClick = { state.tab = ActivitiesTab.LIST },
                text = { Text(stringResource(R.string.tab_activities)) },
            )
            Tab(
                selected = state.tab == ActivitiesTab.BUILDER,
                onClick = state::backToBuilder,
                text = { Text(stringResource(R.string.tab_intent_builder)) },
            )
        }

        if (state.tab == ActivitiesTab.BUILDER) {
            IntentForm(draft = state.draft, bottomPadding = bottomPadding, onPick = state::pick)
        } else {
            ActivitiesSearch(state)
            ActivitiesLists(state, bottomPadding)
        }
    }

    state.details?.let { activity ->
        ActivityDetailsDialog(
            activity = activity,
            onOpen = {
                state.details = null
                state.start(activity)
            },
            onCopy = { copyName(context, activity.name) },
            onBuild = {
                state.details = null
                state.prefill(activity)
            },
            onDismiss = { state.details = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActivitiesTopBar(state: ActivitiesState, onBack: () -> Unit) {
    val pm = LocalContext.current.packageManager
    val packageName = state.chosen
    val apps = state.apps
    val appLabelText =
        remember(packageName, apps) {
            packageName?.let { name -> apps.firstOrNull { it.packageName == name } }?.let { appLabel(pm, it) }
                ?: packageName.orEmpty()
        }
    val onList = state.tab == ActivitiesTab.LIST
    TopAppBar(
        title = {
            Column {
                Text(
                    when {
                        !onList -> stringResource(R.string.tab_intent_builder)
                        state.picking -> stringResource(R.string.intent_choose_activity)
                        packageName == null -> stringResource(R.string.tab_activities)
                        else -> appLabelText
                    },
                    style =
                        if (LocalWatch.current) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onList) {
                    Text(
                        text =
                            if (packageName == null) {
                                pluralStringResource(R.plurals.activities_apps_count, apps.size, apps.size)
                            } else {
                                pluralStringResource(
                                    R.plurals.activities_count,
                                    state.activities.size,
                                    state.activities.size,
                                )
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            BackButton(
                onClick = {
                    when {
                        state.picking -> state.backToBuilder()
                        !onList || packageName == null -> onBack()
                        else -> state.leaveApp()
                    }
                }
            )
        },
        actions = { ActivitiesActions(state) },
    )
}

@Composable
private fun ActivitiesActions(state: ActivitiesState) {
    if (LocalWatch.current && state.tab == ActivitiesTab.LIST && !state.picking) {
        SearchToggleButton(
            open = state.searchOpen,
            onOpenChange = {
                state.searchOpen = it
                if (!it) state.query = ""
            },
            contentDescription = stringResource(R.string.search_apps),
        )
    }
    if (state.tab == ActivitiesTab.BUILDER) {
        IconAction(
            Icons.AutoMirrored.Filled.Send,
            contentDescription =
                stringResource(
                    if (state.draft.operation == IntentOperation.BROADCAST) {
                        R.string.intent_send_broadcast
                    } else {
                        R.string.start
                    }
                ),
            onClick = state::send,
        )
    }
}

@Composable
private fun ActivitiesSearch(state: ActivitiesState) {
    ListSearch(
        query = state.query,
        onQueryChange = { state.query = it },
        hint = stringResource(R.string.search_apps),
        watchOpen = state.searchOpen,
    )
}

@Composable
private fun ActivitiesLists(state: ActivitiesState, bottomPadding: Dp) {
    val pm = LocalContext.current.packageManager
    val query = state.query
    val shownApps = remember(state.apps, query) { state.apps.sortedMatching(query, pm) }
    val shownActivities =
        remember(state.activities, query) { state.activities.matching(query) { listOf(it.title, it.name) } }
    val shownSaved =
        remember(state.saved.list, query) {
            state.saved.list.matching(query) { listOf(it.title, it.name, it.packageName) }
        }
    val savedKeys = remember(state.saved.list) { state.saved.list.mapTo(HashSet()) { it.key } }
    val onApps = state.chosen == null

    ScrollingList(
        modifier = Modifier.fillMaxSize(),
        bottomPadding = bottomPadding,
        overlay = {
            val busy = if (onApps) state.loading else state.activitiesLoading
            val nothing = if (onApps) shownApps.isEmpty() && shownSaved.isEmpty() else shownActivities.isEmpty()
            when {
                busy -> LoadingMessage()
                nothing ->
                    EmptyMessage(
                        stringResource(
                            when {
                                query.isNotBlank() -> R.string.apps_no_match
                                onApps -> R.string.apps_empty
                                else -> R.string.activities_empty
                            }
                        )
                    )
            }
        },
    ) {
        if (onApps) appsList(state, shownSaved, shownApps) else activitiesList(state, shownActivities, savedKeys)
    }
}

private fun LazyListScope.appsList(
    state: ActivitiesState,
    shownSaved: List<ActivityFavorites.Saved>,
    shownApps: List<PackageInfo>,
) {
    if (shownSaved.isNotEmpty()) {
        item(key = "saved_heading") { Note(stringResource(R.string.activities_saved), Modifier.padding(bottom = 4.dp)) }

        items(shownSaved, key = { "saved:" + it.key }) { entry ->
            SavedRow(entry, pi = state.apps.firstOrNull { it.packageName == entry.packageName }, state)
        }

        item(key = "apps_heading") { Note(stringResource(R.string.apps), Modifier.padding(bottom = 4.dp)) }
    }

    items(shownApps, key = { it.rowKey() }) { pi -> AppPickRow(pi, onClick = { state.choose(pi.packageName) }) }
}

private fun LazyListScope.activitiesList(
    state: ActivitiesState,
    shownActivities: List<Activities.Activity>,
    savedKeys: Set<String>,
) {
    state.message?.let { text -> item { Note(stringResource(text), Modifier.padding(bottom = 4.dp), error = true) } }

    item {
        Note(
            stringResource(if (state.picking) R.string.intent_picking else R.string.activities_long_press),
            Modifier.padding(bottom = 4.dp),
        )
    }

    items(shownActivities, key = { it.name }) { activity ->
        ActivityRow(
            activity = activity,
            saved = activity.key in savedKeys,
            onClick = { if (state.picking) state.prefill(activity) else state.start(activity) },
            onLongClick = { state.details = activity },
            onToggleSaved = { state.saved.toggle(activity) },
        )
    }
}

@Composable
private fun SavedRow(entry: ActivityFavorites.Saved, pi: PackageInfo?, state: ActivitiesState) {
    SegmentedCard {
        ListItem(
            modifier = Modifier.clickable { state.startSaved(entry) },
            leadingContent = {
                if (pi != null) AppIcon(pi) else Icon(Icons.Filled.Star, contentDescription = null)
            },
            headlineContent = { Text(entry.title) },
            supportingContent = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                IconButton(onClick = { state.saved.remove(entry) }) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = stringResource(R.string.activities_unsave),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun AppPickRow(pi: PackageInfo, onClick: () -> Unit) {
    val pm = LocalContext.current.packageManager
    SegmentedCard {
        ListItem(
            modifier = Modifier.clickable(onClick = onClick),
            leadingContent = { AppIcon(pi) },
            headlineContent = { Text(appLabel(pm, pi)) },
            supportingContent = { Text(pi.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusChip(text = (pi.activities?.size ?: 0).toString())
                    Icon(Icons.Filled.ChevronRight, contentDescription = null)
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@StringRes
private fun Activities.Activity.stateLabel(): Int =
    when {
        launcher -> R.string.activities_launcher
        exported -> R.string.activities_exported
        else -> R.string.activities_not_exported
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActivityRow(
    activity: Activities.Activity,
    saved: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSaved: () -> Unit,
) {
    SegmentedCard {
        ListItem(
            modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
            headlineContent = { Text(activity.title) },
            supportingContent = { Text(activity.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    StatusChip(
                        minWidth = statusChipMinWidth(ActivityStatusLabels),
                        text = stringResource(activity.stateLabel()),
                        emphasis =
                            if (activity.launcher || !activity.exported) ChipEmphasis.SOFT else ChipEmphasis.NONE,
                    )
                    IconButton(onClick = onToggleSaved) {
                        Icon(
                            if (saved) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription =
                                stringResource(if (saved) R.string.activities_unsave else R.string.save),
                            tint =
                                if (saved) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** The full names a row cuts off, which are what `am start -n` and a bug report need. */
@Composable
private fun ActivityDetailsDialog(
    activity: Activities.Activity,
    onOpen: () -> Unit,
    onCopy: (String) -> Unit,
    onBuild: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(activity.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailLine(stringResource(R.string.package_label), activity.packageName)
                DetailLine(stringResource(R.string.activities_detail_activity), activity.name)
                DetailLine(
                    stringResource(R.string.activities_detail_state),
                    stringResource(activity.stateLabel()),
                )
            }
        },
        confirmButton = {
            PillButton(onClick = onOpen) { Text(stringResource(R.string.activities_open)) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButtonQuiet(onClick = { onCopy(activity.name) }) {
                    Text(stringResource(R.string.copy))
                }
                PillButtonQuiet(onClick = onBuild) {
                    Text(stringResource(R.string.activities_edit_as_intent))
                }
            }
        },
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
