package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.files.FileKind
import moe.shizuku.manager.files.FileOperations
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.files.icon
import moe.shizuku.manager.files.kindOf
import moe.shizuku.manager.files.mimeOf
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.FilesEvent
import moe.shizuku.manager.log.FilesWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.NameDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.ProgressDialog
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.SelectionTopBar

/** Folders are always first, whatever this says. */
private enum class Sort {
    NAME,
    SIZE,
    MODIFIED,
}

/** Whether pasting keeps the originals. */
private enum class ClipMode {
    COPY,
    CUT,
}

private sealed interface Ask {
    val title: Int
    val initial: String

    data class Rename(override val initial: String) : Ask {
        override val title = R.string.rename
    }

    data object Folder : Ask {
        override val title = R.string.files_action_new_folder
        override val initial = ""
    }

    data class Archive(override val initial: String) : Ask {
        override val title = R.string.files_dialog_compress
    }
}

@Stable
private class FilesState(private val context: Context, private val scope: CoroutineScope) {
    var path by mutableStateOf(INTERNAL)
    var entries by mutableStateOf<List<PrivilegedFiles.Entry>?>(null)
    var failure by mutableStateOf<String?>(null)
    var version by mutableIntStateOf(0)
    var sort by mutableStateOf(Sort.NAME)
    var descending by mutableStateOf(false)
    var showHidden by mutableStateOf(false)
    var preview by mutableStateOf<Preview?>(null)

    // By full path, so a selection is about the file and not the row.
    var selected by mutableStateOf(setOf<String>())
    var ask by mutableStateOf<Ask?>(null)
    var confirmingDelete by mutableStateOf(false)

    // Kept across folder changes: copy in one place, paste in another.
    var clipboard by mutableStateOf<Pair<List<String>, ClipMode>?>(null)

    var progress by mutableStateOf<FileOperations.Progress?>(null)
    val cancelling = AtomicBoolean(false)

    // A package opens in this app's installer rather than through "open with".
    var installing by mutableStateOf<String?>(null)

    val selecting: Boolean
        get() = selected.isNotEmpty()

    /** Progress is written from the worker thread on purpose: each write is one assignment of an immutable value. */
    fun start(
        stage: FileOperations.Stage,
        work: suspend ((FileOperations.Progress) -> Unit, () -> Boolean) -> FileOperations.Outcome,
    ) {
        if (progress != null) return
        cancelling.set(false)
        progress = FileOperations.Progress(stage, "", 0, 0)
        scope.launch {
            val result = withContext(Dispatchers.IO) { work({ report -> progress = report }, { cancelling.get() }) }
            progress = null
            if (result is FileOperations.Outcome.Failed) {
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
            version++
        }
    }

    fun selectedPaths(): List<String> =
        entries.orEmpty().filter { joinPath(path, it.name) in selected }.map { joinPath(path, it.name) }

    suspend fun load() {
        entries = null
        failure = null
        val loaded = withContext(Dispatchers.IO) { runCatching { PrivilegedFiles.list(path) } }
        entries = loaded.getOrNull()
        // The platform's own words, e.g. "Permission denied".
        failure = loaded.exceptionOrNull()?.message
    }

    fun open(entry: PrivilegedFiles.Entry) {
        val full = joinPath(path, entry.name)
        when {
            selecting -> selected = toggledIn(selected, full)
            entry.directory -> path = full
            kindOf(entry.name, false) == FileKind.PACKAGE -> installing = full
            !openFileWith(context, full, entry.name) -> preview = Preview.Loading(full)
        }
    }

    /** A single zip is unpacked beside itself; anything else asks for the name of a new zip. */
    fun compressOrExtract() {
        val only = selectedPaths()
        val archive = only.singleOrNull()?.takeIf { it.endsWith(".zip", ignoreCase = true) }
        if (archive != null) {
            start(FileOperations.Stage.EXTRACTING) { report, cancelled ->
                FileOperations.extract(
                    archive,
                    joinPath(path, archive.substringAfterLast('/').removeSuffix(".zip")),
                    report,
                    cancelled,
                )
            }
        } else if (only.isNotEmpty()) {
            ask = Ask.Archive(defaultArchiveName(only))
        }
        selected = emptySet()
    }

    fun paste(paths: List<String>, mode: ClipMode) {
        val target = path
        val cut = mode == ClipMode.CUT
        start(if (cut) FileOperations.Stage.MOVING else FileOperations.Stage.COPYING) { report, cancelled ->
            if (cut) {
                FileOperations.move(paths, target, report, cancelled)
            } else {
                FileOperations.copy(paths, target, report, cancelled)
            }
        }
        // A copy can be pasted again into another folder; a cut is spent.
        if (cut) clipboard = null
        selected = emptySet()
    }

    fun answer(question: Ask, name: String) {
        ask = null
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        when (question) {
            is Ask.Rename -> rename(trimmed)
            is Ask.Folder -> makeFolder(trimmed)
            is Ask.Archive -> {
                val target = joinPath(path, ensureZipSuffix(trimmed))
                val sources = selectedPaths()
                start(FileOperations.Stage.COMPRESSING) { report, cancelled ->
                    FileOperations.compress(sources, target, report, cancelled)
                }
            }
        }
    }

    private fun rename(name: String) {
        val from = selectedPaths().firstOrNull() ?: return
        val to = joinPath(path, name)
        start(FileOperations.Stage.MOVING) { _, _ ->
            runCatching {
                    if (PrivilegedFiles.rename(from, to)) {
                        FileOperations.Outcome.Done
                    } else {
                        FileOperations.Outcome.Failed("could not rename to $name")
                    }
                }
                .getOrElse { FileOperations.Outcome.Failed(it.message ?: "rename failed") }
        }
        selected = emptySet()
    }

    private fun makeFolder(name: String) {
        val target = joinPath(path, name)
        start(FileOperations.Stage.MOVING) { _, _ ->
            runCatching {
                    PrivilegedFiles.mkdir(target)
                    FileOperations.Outcome.Done
                }
                .getOrElse { FileOperations.Outcome.Failed(it.message ?: "could not make the folder") }
        }
    }

    fun deleteSelected() {
        confirmingDelete = false
        val targets = selectedPaths()
        selected = emptySet()
        start(FileOperations.Stage.DELETING) { report, _ -> FileOperations.remove(targets, report) }
    }
}

private fun visibleEntries(
    entries: List<PrivilegedFiles.Entry>?,
    sort: Sort,
    descending: Boolean,
    showHidden: Boolean,
): List<PrivilegedFiles.Entry> {
    val visible = entries.orEmpty().filter { showHidden || !it.name.startsWith(".") }
    val by =
        when (sort) {
            Sort.NAME -> compareBy<PrivilegedFiles.Entry> { it.name.lowercase() }
            Sort.SIZE -> compareBy { it.size }
            Sort.MODIFIED -> compareBy { it.modified }
        }
    return visible.sortedWith(
        compareByDescending<PrivilegedFiles.Entry> { it.directory }.then(if (descending) by.reversed() else by)
    )
}

/**
 * The filesystem as the shell sees it, chiefly `Android/data`, which only the owning app, the shell and root can read.
 * Operations run over the service's descriptors (see [FileOperations]), so they report progress and can be cancelled.
 */
@Composable
fun FilesScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { FilesState(context, scope) }

    LaunchedEffect(state.path, state.version) { state.load() }

    LaunchedEffect(state.path) { state.selected = emptySet() }

    val shown =
        remember(state.entries, state.sort, state.descending, state.showHidden) {
            visibleEntries(state.entries, state.sort, state.descending, state.showHidden)
        }

    state.installing?.let { file ->
        InstallerScreen(
            path = file,
            bottomPadding = bottomPadding,
            onBack = {
                state.installing = null
                state.version++
            },
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.selecting) {
            FilesSelectionBar(state, shown)
        } else {
            BrowseTopBar(state, onBack)
        }

        // Scrolls rather than ellipsises: the end of a deep path is the part being read.
        Text(
            text = state.path,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier =
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Roots.forEach { root ->
                RootChip(
                    label = stringResource(root.label),
                    selected = state.path == root.path,
                    onClick = { state.path = root.path },
                )
            }
        }

        FolderContent(state, shown, bottomPadding)
    }

    FilesDialogs(state)
}

@Composable
private fun ColumnScope.FolderContent(
    state: FilesState,
    shown: List<PrivilegedFiles.Entry>,
    bottomPadding: Dp,
) {
    val current = state.entries
    val failure = state.failure
    when {
        current == null && failure == null -> LoadingMessage()

        !PrivilegedFiles.isAvailable() -> EmptyMessage(stringResource(R.string.files_needs_shizuku))

        failure != null ->
            EmptyMessage(
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                text = stringResource(R.string.files_failed, state.path) + "\n\n" + failure,
            )

        shown.isEmpty() ->
            EmptyMessage(
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                text =
                    stringResource(
                        if (!state.showHidden && current.orEmpty().isNotEmpty()) {
                            R.string.files_all_hidden
                        } else {
                            R.string.files_empty
                        }
                    ),
            )

        else ->
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val listState = rememberLazyListState()
                FileList(state, shown, listState, bottomPadding)
                ScrollToTopButton(
                    listState = listState,
                    bottomPadding = bottomPadding,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
    }
}

@Composable
private fun FileList(
    state: FilesState,
    shown: List<PrivilegedFiles.Entry>,
    listState: LazyListState,
    bottomPadding: Dp,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        File(state.path).parent?.let { parent ->
            item {
                FileRow(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    name = "..",
                    detail = null,
                    selected = false,
                    selecting = state.selecting,
                    onClick = { state.path = parent },
                    onLongClick = {},
                )
            }
        }

        items(shown, key = { it.name }) { entry ->
            val full = joinPath(state.path, entry.name)
            FileRow(
                icon = kindOf(entry.name, entry.directory).icon,
                name = entry.name,
                detail = if (entry.directory) null else detail(entry),
                selected = full in state.selected,
                selecting = state.selecting,
                onClick = { state.open(entry) },
                onLongClick = { state.selected = toggledIn(state.selected, full) },
            )
        }
    }
}

@Composable
private fun FilesSelectionBar(state: FilesState, shown: List<PrivilegedFiles.Entry>) {
    var actionsMenu by remember { mutableStateOf(false) }
    SelectionTopBar(
        title = stringResource(R.string.batch_selected_count, state.selected.size),
        onClear = { state.selected = emptySet() },
    ) {
        IconAction(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.delete)) {
            state.confirmingDelete = true
        }
        IconMenu(
            icon = Icons.Outlined.MoreVert,
            contentDescription = null,
            expanded = actionsMenu,
            onExpandedChange = { actionsMenu = it },
        ) {
            fun pick(action: () -> Unit) {
                actionsMenu = false
                action()
            }
            MenuItem(
                stringResource(R.string.select_all),
                icon = Icons.Outlined.SelectAll,
                onClick = {
                    pick { state.selected = shown.map { joinPath(state.path, it.name) }.toSet() }
                },
            )
            if (state.selected.size == 1) {
                MenuItem(
                    stringResource(R.string.rename),
                    icon = Icons.Outlined.DriveFileRenameOutline,
                    onClick = {
                        pick {
                            state.selectedPaths().firstOrNull()?.let {
                                state.ask = Ask.Rename(it.substringAfterLast('/'))
                            }
                        }
                    },
                )
            }
            fun clip(mode: ClipMode) = pick {
                state.clipboard = state.selectedPaths() to mode
                state.selected = emptySet()
            }
            MenuItem(
                stringResource(R.string.copy),
                icon = Icons.Outlined.ContentCopy,
                onClick = { clip(ClipMode.COPY) },
            )
            MenuItem(
                stringResource(R.string.files_action_cut),
                icon = Icons.Outlined.ContentCut,
                onClick = { clip(ClipMode.CUT) },
            )
            MenuItem(
                stringResource(R.string.files_action_compress),
                icon = Icons.Outlined.FolderZip,
                onClick = { pick(state::compressOrExtract) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseTopBar(state: FilesState, onBack: () -> Unit) {
    DetailTopBar(stringResource(R.string.tab_files), onBack) {
        state.clipboard?.let { (paths, mode) ->
            IconAction(
                Icons.Outlined.ContentPaste,
                contentDescription =
                    stringResource(
                        if (mode == ClipMode.CUT) R.string.files_action_paste_move else R.string.files_action_paste_copy
                    ),
            ) {
                state.paste(paths, mode)
            }
        }
        IconAction(
            Icons.Outlined.CreateNewFolder,
            contentDescription = stringResource(R.string.files_action_new_folder),
        ) {
            state.ask = Ask.Folder
        }
        FilesSortMenu(state)
        IconAction(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.device_refresh)) {
            state.version++
        }
    }
}

@Composable
private fun FilesSortMenu(state: FilesState) {
    var open by remember { mutableStateOf(false) }
    IconMenu(
        icon = Icons.Outlined.Sort,
        contentDescription = stringResource(R.string.sort),
        expanded = open,
        onExpandedChange = { open = it },
    ) {
        fun pick(action: () -> Unit) {
            action()
            open = false
        }
        Sort.entries.forEach { option ->
            MenuItem(
                stringResource(
                    when (option) {
                        Sort.NAME -> R.string.files_sort_name
                        Sort.SIZE -> R.string.files_sort_size
                        Sort.MODIFIED -> R.string.files_sort_modified
                    }
                ),
                onClick = { pick { state.sort = option } },
            )
        }
        MenuItem(
            stringResource(if (state.descending) R.string.files_sort_ascending else R.string.files_sort_descending),
            onClick = { pick { state.descending = !state.descending } },
        )
        MenuItem(
            stringResource(if (state.showHidden) R.string.files_hide_hidden else R.string.files_show_hidden),
            onClick = { pick { state.showHidden = !state.showHidden } },
        )
    }
}

@Composable
private fun FilesDialogs(state: FilesState) {
    state.preview?.let { shown ->
        PreviewDialog(
            preview = shown,
            onDismiss = { state.preview = null },
            onLoaded = { loaded -> state.preview = loaded },
        )
    }

    state.progress?.let { running ->
        OperationProgressDialog(progress = running, onCancel = { state.cancelling.set(true) })
    }

    state.ask?.let { question ->
        NameDialog(
            title = stringResource(question.title),
            initial = question.initial,
            label = stringResource(R.string.name),
            onDismiss = { state.ask = null },
            onConfirm = { name -> state.answer(question, name) },
        )
    }

    if (state.confirmingDelete) {
        ConfirmDialog(
            title = pluralStringResource(R.plurals.files_dialog_delete_title, state.selected.size, state.selected.size),
            message = stringResource(R.string.files_dialog_delete_message),
            onDismiss = { state.confirmingDelete = false },
            onConfirm = state::deleteSelected,
            confirmLabel = stringResource(R.string.delete),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    icon: ImageVector,
    name: String,
    detail: String?,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    SegmentedCard(
        color =
            if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        SegmentedListItem(
            modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
            focusableOnTelevision = false,
            headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                if (detail != null) {
                    Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            leadingContent = { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
            trailingContent = {
                if (selecting) {
                    Checkbox(checked = selected, onCheckedChange = null)
                }
            },
            centerSlots = true,
        )
    }
}

/** Not the app's counted filter chip: a folder's count is unknown until listed, and "0" would be untrue. */
@Composable
private fun RootChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier =
            Modifier.height(34.dp).clip(MaterialTheme.shapes.large).selectable(selected = selected, onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border =
            BorderStroke(
                1.dp,
                if (selected) Color.Transparent else MaterialTheme.colorScheme.outlineVariant,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                color =
                    if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OperationProgressDialog(progress: FileOperations.Progress, onCancel: () -> Unit) {
    ProgressDialog(
        title =
            stringResource(
                when (progress.stage) {
                    FileOperations.Stage.COPYING -> R.string.files_working_copying
                    FileOperations.Stage.MOVING -> R.string.files_working_moving
                    FileOperations.Stage.DELETING -> R.string.files_working_deleting
                    FileOperations.Stage.COMPRESSING -> R.string.files_working_compressing
                    FileOperations.Stage.EXTRACTING -> R.string.files_working_extracting
                }
            ),
        fraction = progress.fraction,
        onCancel = onCancel,
    ) {
        Text(progress.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Hands the file to another app through this app's provider, with a grant scoped to the intent; false if none took it.
 */
internal fun openFileWith(context: Context, path: String, name: String): Boolean {
    val uri =
        Uri.Builder()
            .scheme("content")
            // From the runtime package, which the rename rewrites; the build-time id would miss the provider.
            .authority("${context.packageName}.files")
            .path(path)
            .build()

    val intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeOf(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    return runCatching { context.startActivity(intent) }.isSuccess
}

/** Capped: `/proc` has entries claiming 40 GB. */
// The service relays whatever its side of the binder threw, so any exception is the file being unreadable.
@Suppress("TooGenericExceptionCaught")
private fun loadPreview(path: String): Preview =
    try {
        ParcelFileDescriptor.AutoCloseInputStream(PrivilegedFiles.openRead(path)).use { input -> readHead(input, path) }
    } catch (e: Exception) {
        Log.event(FilesEvent(FilesWhat.NO_PREVIEW, ErrorClass.of(e)))
        Preview.Unreadable(path)
    }

private fun readHead(input: java.io.InputStream, path: String): Preview {
    val buffer = ByteArray(PREVIEW_LIMIT)
    var filled = 0
    while (filled < buffer.size) {
        val read = input.read(buffer, filled, buffer.size - filled)
        if (read <= 0) break
        filled += read
    }

    val text = buffer.copyOf(filled).toString(Charsets.UTF_8)
    return if (text.contains('\u0000')) {
        Preview.NotText(path)
    } else {
        Preview.Shown(path, text, filled == PREVIEW_LIMIT)
    }
}

/** No variant is called `Text`, which would read as the composable. */
private sealed interface Preview {
    val path: String

    data class Loading(override val path: String) : Preview

    data class Shown(override val path: String, val text: String, val truncated: Boolean) : Preview

    data class NotText(override val path: String) : Preview

    data class Unreadable(override val path: String) : Preview
}

@Composable
private fun PreviewDialog(preview: Preview, onDismiss: () -> Unit, onLoaded: (Preview) -> Unit) {
    // Keyed by path, so opening a second file replaces the first rather than racing it.
    LaunchedEffect(preview.path) {
        if (preview !is Preview.Loading) return@LaunchedEffect
        onLoaded(withContext(Dispatchers.IO) { loadPreview(preview.path) })
    }

    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                preview.path.substringAfterLast('/'),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            when (preview) {
                is Preview.Loading -> LoadingIndicator()

                is Preview.Shown ->
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            text = preview.text,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        if (preview.truncated) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.files_preview_truncated),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                is Preview.NotText -> Text(stringResource(R.string.files_preview_binary))

                is Preview.Unreadable -> Text(stringResource(R.string.files_preview_failed))
            }
        },
        confirmButton = {
            PillButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

private data class Root(val path: String, val label: Int)

// The shell's own view of shared storage, which is /sdcard whichever path the app's side would use.
@Suppress("SdCardPath") private const val INTERNAL = "/sdcard"

@Suppress("SdCardPath")
private val Roots =
    listOf(
        Root(INTERNAL, R.string.files_root_internal),
        Root("/sdcard/Android/data", R.string.data),
        Root("/sdcard/Android/obb", R.string.files_root_app_obb),
        Root("/data/local/tmp", R.string.files_root_tmp),
        Root("/system", R.string.system),
        Root("/", R.string.files_root_root),
    )

private const val PREVIEW_LIMIT = 64 * 1024

internal fun joinPath(parent: String, name: String): String =
    if (parent.endsWith("/")) parent + name else "$parent/$name"

internal fun toggledIn(selection: Set<String>, path: String): Set<String> =
    if (path in selection) selection - path else selection + path

internal fun defaultArchiveName(paths: List<String>): String =
    when {
        paths.isEmpty() -> "archive"
        paths.size == 1 -> paths.first().substringAfterLast('/')
        else -> "${paths.size} items"
    }

internal fun ensureZipSuffix(name: String): String = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"

private fun detail(entry: PrivilegedFiles.Entry): String {
    val date = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(entry.modified))
    return "${sizeText(entry.size)} · $date"
}

private fun sizeText(bytes: Long): String {
    val (unit, scale) = SizeUnits.firstOrNull { (_, scale) -> bytes >= scale } ?: return "$bytes B"
    return String.format(Locale.US, "%.1f %s", bytes / scale.toDouble(), unit)
}

private const val KIB = 1024L

private val SizeUnits = listOf("GB" to KIB * KIB * KIB, "MB" to KIB * KIB, "KB" to KIB)
