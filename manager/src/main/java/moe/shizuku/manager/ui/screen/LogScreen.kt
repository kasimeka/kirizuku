package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Process
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.Entry
import moe.shizuku.manager.log.Imported
import moe.shizuku.manager.log.Level
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.InstalledPackages
import moe.shizuku.manager.manage.Logcat
import moe.shizuku.manager.manage.clockTime
import moe.shizuku.manager.ui.component.AppFilterChip
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SearchField
import moe.shizuku.manager.ui.component.WatchSearchField
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.packageLine
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.component.watchWindowHeight
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand
import moe.shizuku.manager.utils.shareAppLog
import moe.shizuku.manager.utils.shareFile

private enum class LogFilter {
    ALL,
    PROBLEMS,
    CRASHES,
}

private enum class LogTab(@param:StringRes val label: Int) {
    APP(R.string.log_tab_app),
    CAPTURE(R.string.log_tab_capture),
    SAVED(R.string.saved),
}

/**
 * This app's own log, and the device's logcat, which needs the shell: `READ_LOGS` has been signature|privileged since
 * Android 4.1.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(bottomPadding: Dp, onBack: () -> Unit) {
    var tab by remember { mutableStateOf(LogTab.APP) }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(stringResource(R.string.tab_log))
                    Text(
                        text = stringResource(tab.label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            windowInsets = watchTopAppBarInsets(),
            navigationIcon = {
                BackButton(onClick = onBack)
            },
        )

        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            LogTab.entries.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    onClick = { tab = entry },
                    text = { Text(stringResource(entry.label)) },
                )
            }
        }

        when (tab) {
            LogTab.APP -> AppLogTab(bottomPadding)
            LogTab.CAPTURE -> CaptureTab(bottomPadding)
            LogTab.SAVED -> SavedTab(bottomPadding)
        }
    }
}

/** The last day of this app's records, and a pull that brings in the Shizuku tags other processes write. */
@Composable
private fun AppLogTab(bottomPadding: Dp) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var tag by remember { mutableStateOf<String?>(null) }
    var pulling by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    var opened by remember { mutableStateOf<Entry?>(null) }

    LaunchedEffect(version) {
        entries = withContext(Dispatchers.IO) { Log.entries() }
    }

    val tags = remember(entries) { mostFrequentEvents(entries) }
    val shown = remember(entries, query, filter, tag) { filterEntries(entries, query, filter, tag) }

    fun toast(message: String, length: Int = Toast.LENGTH_SHORT) {
        Toast.makeText(context, message, length).show()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScrollingChipRow {
            AppFilterChip(
                label = stringResource(R.string.all),
                count = entries.size,
                selected = filter == LogFilter.ALL && tag == null,
                fill = false,
                onClick = {
                    filter = LogFilter.ALL
                    tag = null
                },
            )
            AppFilterChip(
                label = stringResource(R.string.log_filter_problems),
                count = entries.count { it.isProblem() },
                selected = filter == LogFilter.PROBLEMS,
                fill = false,
                onClick = {
                    filter = if (filter == LogFilter.PROBLEMS) LogFilter.ALL else LogFilter.PROBLEMS
                },
            )
            tags.forEach { name ->
                AppFilterChip(
                    label = name,
                    count = entries.count { it.event == name },
                    selected = tag == name,
                    fill = false,
                    onClick = { tag = if (tag == name) null else name },
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconAction(
                Icons.Outlined.Refresh,
                contentDescription = stringResource(R.string.log_refresh),
                enabled = !pulling,
            ) {
                scope.launch {
                    pulling = true
                    val added = withContext(Dispatchers.IO) { pullLogcat() }
                    pulling = false
                    version++
                    if (added > 0) toast(resources.getQuantityString(R.plurals.log_pulled, added, added))
                }
            }
            IconAction(Icons.Outlined.SaveAlt, contentDescription = stringResource(R.string.save)) {
                scope.launch {
                    val file = withContext(Dispatchers.IO) { exportLog(context) }
                    toast(
                        if (file == null) resources.getString(R.string.log_nothing_to_save)
                        else resources.getString(R.string.log_saved, file.name),
                        Toast.LENGTH_LONG,
                    )
                }
            }
            // The whole day of records, not the tail a bug report carries.
            IconAction(Icons.Outlined.Share, contentDescription = stringResource(R.string.log_session_share)) {
                scope.launch {
                    if (!shareAppLog(context)) toast(resources.getString(R.string.log_share_failed))
                }
            }
            IconAction(Icons.Outlined.DeleteSweep, contentDescription = stringResource(R.string.clear)) {
                scope.launch {
                    withContext(Dispatchers.IO) { Log.clear() }
                    setPulledUpTo(0L)
                    version++
                    toast(resources.getString(R.string.log_cleared))
                }
            }
        }

        LogSearchField(query, stringResource(R.string.log_search_hint)) { query = it }

        Box(modifier = Modifier.fillMaxSize()) {
            // Ids per read, not per recomposition, or the list would re-key itself every pass.
            val rows = remember(shown) { shown.mapIndexed { index, entry -> entry.toRow(index.toLong()) } }
            LogLineList(
                lines = rows,
                query = query,
                bottomPadding = bottomPadding,
                onOpen = { id -> opened = shown.getOrNull(id.toInt()) },
            )

            if (shown.isEmpty()) {
                EmptyMessage(
                    stringResource(
                        if (query.isNotBlank() || tag != null) R.string.apps_no_match else R.string.log_empty
                    )
                )
            }
        }
    }

    opened?.let { entry -> RecordDialog(entry, onDismiss = { opened = null }) }
}

/** The whole record, a tap away from its line. */
@Composable
private fun RecordDialog(entry: Entry, onDismiss: () -> Unit) {
    CancelDialog(entry.event, onDismiss = onDismiss) {
        Text(
            text = entry.prettyJson(),
            modifier = Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState()),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
        )
    }
}

/** Shared storage, as Save always put it; a bug report uses the cache instead (see [shareAppLog]). */
private fun exportLog(context: Context): File? {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    return File(dir, "kirizuku-log-$stamp.jsonl").takeIf { Log.export(it) }
}

/** The most frequent events, for the filter chips. */
private fun mostFrequentEvents(entries: List<Entry>): List<String> =
    entries.groupingBy { it.event }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(EVENT_CHIPS)

private const val EVENT_CHIPS = 6

private fun filterEntries(entries: List<Entry>, query: String, filter: LogFilter, event: String?): List<Entry> {
    val byKind =
        when (filter) {
            LogFilter.ALL,
            LogFilter.CRASHES -> entries
            LogFilter.PROBLEMS -> entries.filter { it.isProblem() }
        }
    val byEvent = if (event == null) byKind else byKind.filter { it.event == event }
    val trimmed = query.trim()
    val matching =
        if (trimmed.isBlank()) {
            byEvent
        } else {
            byEvent.filter {
                it.line.contains(trimmed, ignoreCase = true) || it.event.contains(trimmed, ignoreCase = true)
            }
        }
    return matching.reversed()
}

private fun Entry.isProblem() = level == Level.ERROR

private fun Logcat.Line.isProblem() = level == 'W' || level == 'E'

@Composable
private fun CaptureTab(bottomPadding: Dp) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by Logcat.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var chosen by remember { mutableStateOf<Logcat.Scope?>(null) }
    var picking by remember { mutableStateOf(false) }

    val shown =
        remember(state.lines, query, filter) {
            filterLines(state.lines, query, filter)
        }

    val lastCrash = remember(shown.lastOrNull()) { shown.indexOfLast { it.crash } }

    // Follow the tail until the reader scrolls up.
    LaunchedEffect(shown.size, listState.isScrollInProgress) {
        if (listState.isScrollInProgress || shown.isEmpty()) return@LaunchedEffect
        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (last >= shown.size - FOLLOW_SLACK) listState.animateScrollToItem(shown.lastIndex)
    }

    state.stoppedBy?.let { reason ->
        LaunchedEffect(reason) {
            Toast.makeText(context, resources.getString(stopMessage(reason)), Toast.LENGTH_LONG).show()
            Logcat.clearStopReason()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        CaptureControls(
            running = state.running,
            chosen = chosen,
            onToggle = {
                if (Logcat.isRunning()) {
                    Logcat.stop()
                } else if (!Logcat.start(context, chosen ?: Logcat.Scope.Device)) {
                    Toast.makeText(
                            context,
                            resources.getString(R.string.log_capture_needs_shizuku),
                            Toast.LENGTH_LONG,
                        )
                        .show()
                }
            },
            onPick = { picking = true },
        )

        Text(
            text =
                if (state.running) {
                    pluralStringResource(
                        R.plurals.log_capture_running,
                        state.lines.size,
                        state.scopeLabel,
                        state.lines.size,
                        sizeText(state.bytes),
                    )
                } else {
                    stringResource(R.string.log_capture_idle)
                },
            modifier = Modifier.padding(horizontal = 20.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        CaptureFilters(
            lines = state.lines,
            filter = filter,
            onFilter = { filter = it },
            lastCrash = lastCrash,
            listState = listState,
        )

        LogSearchField(query, stringResource(R.string.log_search_hint)) { query = it }

        Box(modifier = Modifier.fillMaxSize()) {
            LogLineList(lines = shown, query = query, bottomPadding = bottomPadding, listState = listState)

            if (shown.isEmpty()) {
                EmptyMessage(
                    stringResource(
                        when {
                            query.isNotBlank() || filter != LogFilter.ALL -> R.string.apps_no_match
                            state.running -> R.string.log_capture_waiting
                            else -> R.string.log_capture_empty
                        }
                    )
                )
            }
        }
    }

    if (picking) {
        AppPickerDialog(
            onDismiss = { picking = false },
            onPick = { picked ->
                chosen = picked
                picking = false
            },
        )
    }
}

@StringRes
private fun stopMessage(reason: Logcat.StopReason): Int =
    when (reason) {
        Logcat.StopReason.SIZE -> R.string.log_capture_stopped_size
        Logcat.StopReason.TIME -> R.string.log_capture_stopped_time
        Logcat.StopReason.ENDED -> R.string.log_capture_stopped_ended
    }

@Composable
private fun CaptureControls(
    running: Boolean,
    chosen: Logcat.Scope?,
    onToggle: () -> Unit,
    onPick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onToggle,
            enabled = ShizukuStateMachine.isRunning() || Logcat.isRunning(),
        ) {
            Icon(
                if (running) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                contentDescription = null,
            )
            Text(
                text = stringResource(if (running) R.string.stop else R.string.start),
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        // Outlined so the scope reads as a control rather than a label beside Start.
        OutlinedButton(
            onClick = onPick,
            enabled = !running,
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = chosen?.label ?: stringResource(R.string.log_capture_device),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
    }
}

@Composable
private fun CaptureFilters(
    lines: List<Logcat.Line>,
    filter: LogFilter,
    onFilter: (LogFilter) -> Unit,
    lastCrash: Int,
    listState: LazyListState,
) {
    ScrollingChipRow {
        AppFilterChip(
            label = stringResource(R.string.all),
            count = lines.size,
            selected = filter == LogFilter.ALL,
            fill = false,
            onClick = { onFilter(LogFilter.ALL) },
        )
        AppFilterChip(
            label = stringResource(R.string.log_filter_problems),
            count = lines.count { it.isProblem() },
            selected = filter == LogFilter.PROBLEMS,
            fill = false,
            onClick = { onFilter(LogFilter.PROBLEMS) },
        )
        AppFilterChip(
            label = stringResource(R.string.log_filter_crashes),
            count = lines.count { it.crash },
            selected = filter == LogFilter.CRASHES,
            fill = false,
            onClick = { onFilter(LogFilter.CRASHES) },
        )
        if (lastCrash >= 0) {
            val jump = rememberCoroutineScope()
            PillButtonQuiet(onClick = { jump.launch { listState.animateScrollToItem(lastCrash) } }) {
                Text(stringResource(R.string.log_capture_jump))
            }
        }
    }
}

@Composable
private fun SavedTab(bottomPadding: Dp) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var sessions by remember { mutableStateOf<List<Logcat.Session>>(emptyList()) }
    var viewing by remember { mutableStateOf<Logcat.Session?>(null) }
    var version by remember { mutableIntStateOf(0) }

    LaunchedEffect(version) {
        sessions = withContext(Dispatchers.IO) { Logcat.sessions(context) }
    }

    val open = viewing
    if (open != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackButton(onClick = { viewing = null })
                Text(open.file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Box(modifier = Modifier.weight(1f))
                IconAction(Icons.Outlined.Share, contentDescription = stringResource(R.string.log_session_share)) {
                    shareFile(context, open.file)
                }
            }
            LogLineList(
                lines = Logcat.read(open),
                query = "",
                bottomPadding = bottomPadding,
            )
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding),
        ) {
            items(sessions, key = { it.name }) { session ->
                SessionRow(
                    session = session,
                    onOpen = { viewing = session },
                    onShare = { shareFile(context, session.file) },
                    onDelete = {
                        scope.launch {
                            val done = withContext(Dispatchers.IO) { Logcat.delete(session) }
                            version++
                            Toast.makeText(
                                    context,
                                    resources.getString(
                                        if (done) R.string.log_session_deleted else R.string.log_session_busy,
                                        session.name,
                                    ),
                                    Toast.LENGTH_SHORT,
                                )
                                .show()
                        }
                    },
                )
                HorizontalDivider()
            }
        }

        if (sessions.isEmpty()) EmptyMessage(stringResource(R.string.log_capture_empty))

        ScrollToTopButton(
            listState = listState,
            bottomPadding = bottomPadding,
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

@Composable
private fun SessionRow(
    session: Logcat.Session,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val state by Logcat.state.collectAsStateWithLifecycle()
    val running = Logcat.isRunning() && state.file == session.file

    ListItem(
        modifier = Modifier.clickable(onClick = onOpen),
        headlineContent = { Text(session.file.name, maxLines = 1) },
        supportingContent = {
            Text(
                text =
                    buildString {
                        append(
                            if (session.packageName.isEmpty()) stringResource(R.string.log_capture_device)
                            else session.packageName
                        )
                        append(" · ")
                        append(sizeText(session.bytes))
                        if (running) {
                            append(" · ")
                            append(stringResource(R.string.log_session_running))
                        }
                    },
                maxLines = 1,
            )
        },
        trailingContent = {
            Row {
                if (!running) {
                    IconAction(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.delete),
                        onClick = onDelete,
                    )
                }
                IconAction(
                    Icons.Outlined.Share,
                    contentDescription = stringResource(R.string.log_session_share),
                    onClick = onShare,
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun AppPickerDialog(onDismiss: () -> Unit, onPick: (Logcat.Scope.App) -> Unit) {
    val context = LocalContext.current
    val pm = context.packageManager
    val pick = { pi: PackageInfo ->
        onPick(
            Logcat.Scope.App(
                packageName = pi.packageName,
                label = appLabel(pm, pi),
                uid = pi.applicationInfo?.uid ?: 0,
            )
        )
    }

    var apps by remember { mutableStateOf<List<PackageInfo>>(emptyList()) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { InstalledPackages.all(context, 0) }
    }

    val shown =
        remember(apps, query) {
            val trimmed = query.trim()
            val filtered =
                if (trimmed.isBlank()) {
                    apps
                } else {
                    apps.filter {
                        appLabel(pm, it).contains(trimmed, ignoreCase = true) ||
                            it.packageName.contains(trimmed, ignoreCase = true)
                    }
                }
            filtered.sortedBy { appLabel(pm, it).lowercase() }.take(200)
        }

    if (LocalWatch.current) {
        // The dialog's list is taller than a watch, so a full-height sheet instead.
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
                    modifier = Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 48.dp, bottom = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.log_capture_choose),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconAction(
                            Icons.Filled.Close,
                            contentDescription = stringResource(android.R.string.cancel),
                            onClick = onDismiss,
                        )
                    }
                    WatchSearchField(query, stringResource(R.string.search_apps), onQuery = { query = it })
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(shown, key = { it.rowKey() }) { pi ->
                            ListItem(
                                modifier = Modifier.clickable { pick(pi) },
                                headlineContent = { Text(appLabel(pm, pi), maxLines = 1) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    CancelDialog(stringResource(R.string.log_capture_choose), onDismiss = onDismiss) {
        Column {
            LogSearchField(query, stringResource(R.string.search_apps)) { query = it }
            LazyColumn(modifier = Modifier.height(420.dp)) {
                items(shown, key = { it.rowKey() }) { pi ->
                    ListItem(
                        modifier = Modifier.clickable { pick(pi) },
                        headlineContent = { Text(appLabel(pm, pi), maxLines = 1) },
                        supportingContent = { Text(pi.packageLine(), maxLines = 1) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
    }
}

@Composable
private fun ScrollingChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun LogSearchField(query: String, hint: String, onQueryChange: (String) -> Unit) {
    SearchField(
        query = query,
        onQueryChange = onQueryChange,
        hint = hint,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
    )
}

private fun filterLines(lines: List<Logcat.Line>, query: String, filter: LogFilter): List<Logcat.Line> {
    val byKind =
        when (filter) {
            LogFilter.ALL -> lines
            LogFilter.PROBLEMS -> lines.filter { it.isProblem() }
            LogFilter.CRASHES -> lines.filter { it.crash }
        }
    val trimmed = query.trim()
    if (trimmed.isBlank()) return byKind
    return byKind.filter {
        it.message.contains(trimmed, ignoreCase = true) || it.tag.contains(trimmed, ignoreCase = true)
    }
}

@Composable
private fun LogLineList(
    lines: List<Logcat.Line>,
    query: String,
    bottomPadding: Dp,
    listState: LazyListState = rememberLazyListState(),
    /** Opens the line with this id; lines are not tappable without it. */
    onOpen: ((Long) -> Unit)? = null,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Keyed on identity: a log holds lines identical in every field, and a repeated key crashes.
            items(lines, key = { it.id }) { line ->
                LogLine(line, query, onOpen)
            }
        }

        ScrollToTopButton(
            listState = listState,
            bottomPadding = bottomPadding,
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

@Composable
private fun LogLine(line: Logcat.Line, query: String, onOpen: ((Long) -> Unit)?) {
    val tone =
        when {
            line.crash -> MaterialTheme.colorScheme.error
            line.level == 'E' -> MaterialTheme.colorScheme.error
            line.level == 'W' -> MaterialTheme.colorScheme.tertiary
            line.level == 'D' -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        }

    Surface(
        color = if (line.crash) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f) else Color.Transparent,
        modifier = if (onOpen == null) Modifier else Modifier.clickable { onOpen(line.id) },
    ) {
        Text(
            text =
                buildAnnotatedString {
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                        append("${clockTime(line.at)}  ")
                    }
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(line.tag) }
                    append("  ")
                    if (query.isBlank()) append(line.message) else appendMarked(line.message, query)
                },
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = tone,
        )
    }
}

private fun AnnotatedString.Builder.appendMarked(message: String, query: String) {
    var index = 0
    while (true) {
        val at = message.indexOf(query, index, ignoreCase = true)
        if (at < 0) {
            append(message.substring(index))
            return
        }
        append(message.substring(index, at))
        withStyle(SpanStyle(background = MarkBackground)) {
            append(message.substring(at, at + query.length))
        }
        index = at + query.length
    }
}

private val MarkBackground = Color(0x66FFB74D)

/** The newest logcat line stored, persisted so a pull never stores a window twice, even across restarts (#122). */
private const val PREF_PULLED_UP_TO = "log_pulled_up_to"

private fun pulledUpTo(): Long = ShizukuSettings.getPreferences().getLong(PREF_PULLED_UP_TO, 0L)

private fun setPulledUpTo(at: Long) {
    ShizukuSettings.getPreferences().edit { putLong(PREF_PULLED_UP_TO, at) }
}

/** The API's and the server's lines only exist in logcat; this app's own are its records. Blocking. */
private fun pullLogcat(): Int {
    val filter = SHIZUKU_TAGS.joinToString(" ") { "$it:V" }
    val out = runShellCommand("logcat -d -v epoch -t 600 $filter '*:S' 2>/dev/null") ?: return 0

    val since = pulledUpTo()
    val pulled =
        out.lineSequence()
            .mapNotNull { line ->
                val match = LOGCAT.find(line)?.groupValues ?: return@mapNotNull null
                val pid = match[GROUP_PID].toIntOrNull()
                val tag = match[GROUP_TAG].trim()
                val at = match[GROUP_EPOCH].toDoubleOrNull()?.times(MILLIS_PER_SECOND)?.toLong()
                when {
                    at == null || at <= since -> null
                    OWN_TAGS.any { tag.startsWith(it) } -> null
                    // Every app embedding the API writes this tag on each server start; only ours belongs here (#122).
                    tag == "ShizukuApplication" && pid != Process.myPid() -> null
                    else -> {
                        val level = if (match[GROUP_LEVEL] in ERROR_LEVELS) Level.ERROR else Level.INFO
                        Imported(at, level, tag, match[GROUP_MESSAGE].trim())
                    }
                }
            }
            .toList()
    Log.import(pulled)
    pulled.maxOfOrNull { it.timeMs }?.let(::setPulledUpTo)
    return pulled.size
}

private val ERROR_LEVELS = setOf("E", "F")

private const val MILLIS_PER_SECOND = 1000

private val SHIZUKU_TAGS =
    listOf(
        "Shizuku",
        "ShizukuServer",
        "ShizukuStarter",
        "ShizukuApi",
        "ShizukuManager",
        "ShizukuWatchdog",
        "ShizukuStateMachine",
        "ShizukuApplication",
    )

private const val GROUP_EPOCH = 1
private const val GROUP_PID = 2
private const val GROUP_LEVEL = 3
private const val GROUP_TAG = 4
private const val GROUP_MESSAGE = 5

/** `-v epoch`: `" 1790809925.077 11885 11885 I ShizukuApi: message"`, the timestamp space-padded. */
private val LOGCAT = Regex("""^\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+([VDIWEF])\s+(.+?):\s?(.*)$""")

private val OWN_TAGS = listOf(AppConstants.TAG, "ShizukuWatchdog", "ShizukuStateMachine")

private fun Entry.toRow(id: Long) =
    Logcat.Line(
        at = timeMs,
        level = if (level == Level.ERROR) 'E' else 'I',
        pid = 0,
        tag = event,
        message = if (unfinished) "$line, and never finished" else line,
        id = id,
    )

private const val KIB = 1024L
private const val MIB = KIB * KIB

private const val FOLLOW_SLACK = 3

private fun sizeText(bytes: Long): String =
    when {
        bytes >= MIB -> "%.1f MB".format(bytes / MIB.toDouble())
        bytes >= KIB -> "${bytes / KIB} kB"
        else -> "$bytes B"
    }
