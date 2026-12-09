@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package moe.shizuku.manager.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.InstalledPackages
import moe.shizuku.manager.shell.LibraryCommand
import moe.shizuku.manager.shell.ShellBookmarks
import moe.shizuku.manager.shell.ShellCommands
import moe.shizuku.manager.shell.ShellContinuity
import moe.shizuku.manager.shell.ShellHistory
import moe.shizuku.manager.shell.ShellHostCommands
import moe.shizuku.manager.shell.ShellLine
import moe.shizuku.manager.shell.ShellOutput
import moe.shizuku.manager.shell.ShellSession
import moe.shizuku.manager.shell.ShellSuggestion
import moe.shizuku.manager.shell.ShellSuggestions
import moe.shizuku.manager.shell.SuggestionSource
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.NameDialog
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.TitleWithSubtitle
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.stripHtmlTags
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

/** Scrollback kept; `logcat` would otherwise grow without end. */
private const val MAX_LINES = 2000

private const val CWD_SHOWN = 24

private const val UNDO_WINDOW_MS = 8000L

/** Read-only commands run on a tap; [insertOnly] ones change the device, so they are only written into the input. */
private data class QuickCommand(
    @param:StringRes val label: Int,
    val command: String,
    val insertOnly: Boolean = false,
    /** Whether an argument follows the package; a space is left for it. */
    val needsArgument: Boolean = true,
)

private val QUICK =
    listOf(
        QuickCommand(R.string.battery, "dumpsys battery"),
        QuickCommand(R.string.storage, "df -h /data /sdcard"),
        QuickCommand(R.string.device, "getprop ro.product.model; getprop ro.build.version.release"),
        QuickCommand(R.string.shell_quick_apps, "pm list packages -3 | sort"),
        QuickCommand(R.string.grant_permission, "pm grant ", insertOnly = true),
        QuickCommand(R.string.revoke_permission, "pm revoke ", insertOnly = true),
        QuickCommand(R.string.shell_quick_app_ops, "cmd appops set ", insertOnly = true),
        QuickCommand(R.string.force_stop, "am force-stop ", insertOnly = true, needsArgument = false),
    )

/** The session, output and its channel are [ShellContinuity]'s and outlive the screen; this is the rest. */
private class ShellState(
    private val context: Context,
    private val scope: CoroutineScope,
    fieldState: MutableState<TextFieldValue>,
) {
    val session = ShellContinuity.session
    val lines = ShellContinuity.lines
    // Written off the main thread and drained on it, so streaming output is not a recomposition per line.
    val incoming = ShellContinuity.incoming

    // A TextFieldValue so a chip that fills the input can put the caret after what it wrote.
    var field by fieldState
    var running by mutableStateOf(false)
    var cwd by mutableStateOf(session.cwd)
    val focus = FocusRequester()
    var pickFor by mutableStateOf<QuickCommand?>(null)

    var historyOpen by mutableStateOf(false)

    var bookmarks by mutableStateOf(ShellBookmarks.load(context))
    var sheetOpen by mutableStateOf(false)
    var naming by mutableStateOf<NameRequest?>(null)
    var sortByName by mutableStateOf(false)
    val feedback = SnackbarHostState()
    // A snackbar would sit behind the modal sheet, so the undo offer is in the sheet's header.
    var undoable by mutableStateOf<ShellBookmarks.Bookmark?>(null)

    // A library command with placeholders is asked about before it goes in the input.
    var libraryOpen by mutableStateOf(false)
    var libraryQuery by mutableStateOf("")
    var pending by mutableStateOf<LibraryCommand?>(null)
    var values by mutableStateOf<Map<String, String>>(emptyMap())
    var packageFor by mutableStateOf<String?>(null)

    // Matches are marked, not filtered: in a dump the line above the answer is usually part of it.
    var searching by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var matchAt by mutableIntStateOf(0)
    var menuOpen by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    val searchFocus = FocusRequester()

    var installed by mutableStateOf<List<PackageInfo>>(emptyList())
    // Null while there is no server to run as.
    var uid by mutableStateOf<Int?>(null)
    var history by mutableStateOf(ShellHistory.load(context))
    // Into [history], newest first; null is the blank input the arrows walk back from.
    var historyIndex by mutableStateOf<Int?>(null)

    fun feed(line: ShellLine) {
        incoming.trySend(line)
    }

    fun notify(@StringRes message: Int) {
        scope.launch { feedback.showSnackbar(context.getString(message)) }
    }

    fun submit(raw: String) {
        // `adb shell ls` arrives out of habit: the prefix is dropped, and the output says so.
        val inner = ShellSuggestions.withoutAdbPrefix(raw)
        val command = unquoted((inner ?: raw).trim())
        if (command.isEmpty() || running) return

        field = TextFieldValue("")
        // Ours, not the shell's: without a terminal it would print escape codes.
        if (command == "clear") {
            lines.clear()
        } else {
            if (inner != null)
                feed(ShellLine(context.getString(R.string.shell_adb_prefix_dropped), ShellLine.Kind.INFO))
            feed(ShellLine("$cwd $ $command", ShellLine.Kind.COMMAND))
            history = ShellHistory.record(context, command)
            historyIndex = null
            dispatch(command)
        }
    }

    private fun dispatch(command: String) {
        // Host-side adb commands get a hint, since "not found" from the device shell explains nothing.
        val hostHint = ShellHostCommands.hintFor(command)
        when {
            session.isPlainCd(command) -> changeDirectory(session.cdTarget(command))
            session.export(command) ->
                feed(ShellLine("exported ${command.trim().removePrefix("export").trim()}", ShellLine.Kind.INFO))
            command == "exit" -> feed(ShellLine(context.getString(R.string.shell_exit_note), ShellLine.Kind.INFO))
            hostHint != null -> feed(ShellLine(context.getString(hostHint).stripHtmlTags(), ShellLine.Kind.INFO))
            else -> run(command)
        }
    }

    private fun changeDirectory(target: String) {
        running = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { session.cd(target) }.getOrDefault(false) }
            if (!ok) feed(ShellLine("cd: no such directory: $target", ShellLine.Kind.ERROR))
            cwd = session.cwd
            running = false
        }
    }

    private fun run(command: String) {
        running = true
        scope.launch {
            val code = withContext(Dispatchers.IO) { runCatching { session.run(command, ::feed) }.getOrDefault(-1) }
            if (code != 0) feed(ShellLine("exit $code", ShellLine.Kind.EXIT))
            running = false
        }
    }

    fun fill(text: String) {
        field = TextFieldValue(text, TextRange(text.length))
        focus.requestFocus()
    }

    fun fillFromChip(quick: QuickCommand, packageName: String) {
        fill(
            buildString {
                append(quick.command)
                append(packageName)
                if (quick.needsArgument) append(' ')
            }
        )
    }

    /** Only the first non-blank line: a shell runs one line, and three would only look like three commands. */
    fun pasteFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text =
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()

        if (text.isNullOrEmpty()) {
            notify(R.string.shell_paste_empty)
            return
        }

        val single = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        fill(single)
    }

    fun name(request: NameRequest, name: String) {
        when (request) {
            is NameRequest.Rename -> {
                ShellBookmarks.rename(context, request.bookmark.id, name)
                bookmarks = ShellBookmarks.load(context)
            }

            is NameRequest.Save -> saveBookmark(request.command, name)
        }
        naming = null
    }

    private fun saveBookmark(command: String, name: String) {
        if (command.isBlank()) return
        bookmarks = listOf(ShellBookmarks.add(context, name, command)) + bookmarks
        notify(R.string.saved)
    }

    fun deleteBookmark(bookmark: ShellBookmarks.Bookmark) {
        bookmarks = bookmarks.filterNot { it.id == bookmark.id }
        ShellBookmarks.remove(context, bookmark.id)
        undoable = bookmark
    }

    fun recall(direction: Int) {
        if (history.isEmpty()) return

        val index = ((historyIndex ?: -1) - direction).coerceIn(-1, history.size - 1).takeIf { it >= 0 }
        historyIndex = index
        val recalled = index?.let { history[it].command }.orEmpty()
        field = TextFieldValue(recalled, TextRange(recalled.length))
    }

    fun copy(clipboard: Clipboard, text: String) {
        scope.launch {
            notify(
                if (copyToClipboard(clipboard, text)) R.string.toast_copied_to_clipboard else R.string.shell_copy_failed
            )
        }
    }
}

/** A command copied from a guide often arrives wrapped in quotes, which the shell would pass on. */
internal fun unquoted(command: String): String {
    val quoted = command.length >= 2 && listOf("\"", "'").any { command.startsWith(it) && command.endsWith(it) }
    return if (quoted) command.substring(1, command.length - 1).trim() else command
}

/** Every command is its own process (see [ShellSession]), with the working directory and exports carried over. */
@Composable
fun ShellScreen(bottomPadding: Dp = 0.dp, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val fieldState = rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val state = remember { ShellState(context, scope, fieldState) }
    val listState = rememberLazyListState()
    val lines = state.lines

    LaunchedEffect(state.searching) {
        if (state.searching) {
            val _ = runCatching { state.searchFocus.requestFocus() }
        }
    }

    val printed = remember(lines.size) { lines.map { it.text } }
    val matches = remember(lines.size, state.searchQuery) { ShellOutput.matchingLines(printed, state.searchQuery) }

    val saveOutput =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val saved =
                runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(printed.joinToString("\n").toByteArray())
                        }
                        true
                    }
                    .getOrDefault(false)
            state.notify(if (saved) R.string.saved else R.string.shell_output_save_failed)
        }

    val suggestions = remember(state.installed) { ShellSuggestions.from(context.packageManager, state.installed) }

    LaunchedEffect(Unit) {
        // The shell's view of packages, not this app's: suggestions cover apps this app cannot see.
        state.installed =
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION") InstalledPackages.all(context, PackageManager.GET_PERMISSIONS)
            }
        state.uid =
            withContext(Dispatchers.IO) {
                runCatching { if (Shizuku.pingBinder()) Shizuku.requireServer().uid else null }.getOrNull()
            }
        state.feed(ShellLine(resources.getString(R.string.shell_intro), ShellLine.Kind.INFO))
        state.cwd =
            withContext(Dispatchers.IO) {
                runCatching { state.session.openInPreferredDirectory() }.getOrDefault(state.session.cwd)
            }
    }

    LaunchedEffect(state.matchAt, matches) {
        matches.getOrNull(state.matchAt)?.let { listState.animateScrollToItem(it) }
    }

    LaunchedEffect(Unit) {
        for (line in state.incoming) {
            val atBottom = !listState.canScrollForward
            lines.add(line)
            if (lines.size > MAX_LINES) lines.removeRange(0, lines.size - MAX_LINES)
            if (atBottom) listState.scrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier =
            Modifier.fillMaxSize()
                .imePadding()
                // The navigation bar floats over the page; the input line must end above it.
                .padding(bottom = bottomPadding)
    ) {
        if (state.searching) {
            ShellSearchBar(state, matches)
        } else {
            ShellTopBar(state, printed, onBack, onSave = { saveOutput.launch(defaultFileName()) })
        }

        CwdLine(state.cwd)

        if (!ShizukuStateMachine.isRunning()) NeedsBackendNotice()

        OutputLog(state, listState, matches)

        if (!state.expanded) {
            ChipRow(state, suggestions)
            InputRow(state)
        }
    }

    ShellDialogs(state)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellSearchBar(state: ShellState, matches: List<Int>) {
    TopAppBar(
        title = {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = {
                    state.searchQuery = it
                    state.matchAt = 0
                },
                modifier = Modifier.fillMaxWidth().focusRequester(state.searchFocus),
                placeholder = { Text(stringResource(R.string.shell_search_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
            )
        },
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            IconAction(Icons.Filled.Close, contentDescription = stringResource(R.string.shell_search_close)) {
                state.searching = false
                state.searchQuery = ""
            }
        },
        actions = {
            if (state.searchQuery.isNotBlank()) {
                Text(
                    stringResource(
                        R.string.shell_search_position,
                        if (matches.isEmpty()) 0 else state.matchAt + 1,
                        matches.size,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconAction(
                    Icons.Filled.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.shell_search_previous),
                    enabled = matches.isNotEmpty(),
                ) {
                    state.matchAt = (state.matchAt - 1 + matches.size) % matches.size
                }
                IconAction(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.shell_search_next),
                    enabled = matches.isNotEmpty(),
                ) {
                    state.matchAt = (state.matchAt + 1) % matches.size
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellTopBar(state: ShellState, printed: List<String>, onBack: (() -> Unit)?, onSave: () -> Unit) {
    val watch = LocalWatch.current
    TopAppBar(
        title = {
            TitleWithSubtitle(stringResource(R.string.shell), backendStatus(state.uid, watch))
        },
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            if (onBack != null) {
                BackButton(onClick = onBack)
            }
        },
        actions = {
            IconAction(
                Icons.Filled.ContentPaste,
                contentDescription = stringResource(R.string.shell_paste),
                onClick = state::pasteFromClipboard,
            )
            if (!watch && state.field.text.isNotBlank()) {
                IconAction(
                    Icons.Outlined.BookmarkAdd,
                    contentDescription = stringResource(R.string.shell_bookmark_save),
                ) {
                    state.naming = NameRequest.Save(command = state.field.text.trim())
                }
            }
            if (state.lines.isNotEmpty()) {
                if (!watch) {
                    IconAction(Icons.Filled.Search, contentDescription = stringResource(R.string.shell_search)) {
                        state.searching = true
                    }
                }
                OutputMenu(state, printed, onSave)
            }
        },
    )
}

@Composable
private fun backendStatus(uid: Int?, watch: Boolean): String =
    if (uid != null) {
        stringResource(
            if (watch) R.string.shell_backend_shizuku_status_short else R.string.shell_backend_shizuku_status,
            uid,
        )
    } else {
        stringResource(if (watch) R.string.shell_backend_offline_short else R.string.shell_backend_offline)
    }

@Composable
private fun OutputMenu(state: ShellState, printed: List<String>, onSave: () -> Unit) {
    val clipboard = LocalClipboard.current
    fun closing(action: () -> Unit): () -> Unit = {
        state.menuOpen = false
        action()
    }
    IconMenu(
        icon = Icons.Filled.MoreVert,
        contentDescription = stringResource(R.string.shell_more),
        expanded = state.menuOpen,
        onExpandedChange = { state.menuOpen = it },
    ) {
        if (LocalWatch.current) {
            MenuItem(stringResource(R.string.shell_search), onClick = closing { state.searching = true })
        }
        MenuItem(
            stringResource(R.string.copy),
            onClick =
                closing {
                    val text = ShellOutput.clipboardText(printed)
                    if (text == null) {
                        state.notify(R.string.shell_copy_too_large)
                    } else {
                        state.copy(clipboard, text)
                    }
                },
        )
        MenuItem(stringResource(R.string.save), onClick = closing(onSave))
        MenuItem(
            stringResource(if (state.expanded) R.string.shell_collapse else R.string.shell_expand),
            onClick = closing { state.expanded = !state.expanded },
        )
        MenuItem(stringResource(R.string.clear), onClick = closing { state.lines.clear() })
    }
}

// A refused clip (too large for the binder, or not allowed) arrives as whatever the other process threw.
@Suppress("TooGenericExceptionCaught")
internal suspend fun copyToClipboard(clipboard: Clipboard, text: String): Boolean =
    try {
        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("plain text", text)))
        true
    } catch (e: Exception) {
        Log.event(AppEvent(AppWhat.SHELL_OUTPUT_COPY_FAILED, ErrorClass.of(e)))
        false
    }

@Composable
private fun CwdLine(cwd: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            // The tail says where you are, so a long path loses its beginning.
            text = if (cwd.length > CWD_SHOWN) "…" + cwd.takeLast(CWD_SHOWN - 1) else cwd,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun NeedsBackendNotice() {
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceContainerHighest,
                    RoundedCornerShape(12.dp),
                )
                .padding(16.dp)
    ) {
        Text(
            stringResource(R.string.shell_needs_a_backend),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ColumnScope.OutputLog(state: ShellState, listState: LazyListState, matches: List<Int>) {
    val scope = rememberCoroutineScope()
    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            itemsIndexed(state.lines, key = { _, line -> line.id }) { index, line ->
                // Per line: a selection spanning lazy items can name a dropped line, and Compose throws on it.
                SelectionContainer {
                    OutputLineText(
                        line = line,
                        query = if (state.searching) state.searchQuery else "",
                        current = matches.getOrNull(state.matchAt) == index,
                    )
                }
            }
        }
        if (listState.canScrollForward) {
            SmallFloatingActionButton(
                onClick = {
                    scope.launch {
                        if (state.lines.isNotEmpty()) listState.animateScrollToItem(state.lines.lastIndex)
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) {
                Icon(
                    Icons.Rounded.KeyboardDoubleArrowDown,
                    contentDescription = stringResource(R.string.shell_jump_to_newest),
                )
            }
        }

        SnackbarHost(
            hostState = state.feedback,
            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
        )
    }
}

/** Quick commands when the input is empty, suggestions once typing starts, at a fixed height so the log stays put. */
@Composable
private fun ChipRow(state: ShellState, suggestions: SuggestionSource) {
    val text = state.field.text
    Box(modifier = Modifier.fillMaxWidth().height(64.dp)) {
        val offered =
            remember(text, suggestions) {
                if (text.isBlank()) emptyList() else ShellSuggestions.forInput(text, suggestions)
            }
        LazyRow(
            modifier = Modifier.align(Alignment.CenterStart),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                ToolChip(R.string.history, Icons.Outlined.History, enabled = !state.running) {
                    state.historyOpen = true
                }
            }
            item {
                ToolChip(R.string.saved, Icons.Outlined.BookmarkBorder, enabled = !state.running) {
                    state.sheetOpen = true
                }
            }
            item {
                ToolChip(R.string.shell_library, Icons.Outlined.LibraryBooks, enabled = !state.running) {
                    state.libraryOpen = true
                }
            }
            if (text.isBlank()) {
                items(QUICK) { quick ->
                    AssistChip(
                        onClick = { if (quick.insertOnly) state.pickFor = quick else state.submit(quick.command) },
                        enabled = !state.running,
                        label = { Text(stringResource(quick.label)) },
                    )
                }
            } else {
                items(offered) { suggestion ->
                    SuggestionCard(
                        suggestion = suggestion,
                        onClick = { state.fill(ShellSuggestions.insertInto(text, suggestion.insert)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolChip(@StringRes label: Int, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = { Text(stringResource(label)) },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
    )
}

@Composable
private fun InputRow(state: ShellState) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = state.field,
            onValueChange = { state.field = it },
            modifier = Modifier.weight(1f).focusRequester(state.focus),
            placeholder = { Text(stringResource(R.string.shell_input_hint)) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { state.submit(state.field.text) }),
            colors =
                OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                ),
        )
        IconAction(
            Icons.Filled.KeyboardArrowUp,
            contentDescription = stringResource(R.string.shell_history_previous),
            enabled = state.history.isNotEmpty(),
        ) {
            state.recall(-1)
        }
        IconAction(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = stringResource(R.string.shell_history_next),
            enabled = state.history.isNotEmpty(),
        ) {
            state.recall(1)
        }
        if (state.running) {
            IconAction(Icons.Filled.Stop, contentDescription = stringResource(R.string.stop)) { state.session.stop() }
        } else {
            IconAction(
                Icons.Filled.Send,
                contentDescription = stringResource(R.string.run),
                enabled = state.field.text.isNotBlank(),
            ) {
                state.submit(state.field.text)
            }
        }
    }
}

@Composable
private fun ShellDialogs(state: ShellState) {
    val context = LocalContext.current

    state.naming?.let { request ->
        NameDialog(
            title =
                stringResource(if (request is NameRequest.Rename) R.string.rename else R.string.shell_bookmark_save),
            initial = request.initialName(),
            label = stringResource(R.string.name),
            onDismiss = { state.naming = null },
            onConfirm = { name -> state.name(request, name) },
        )
    }

    if (state.historyOpen) {
        ShellHistorySheet(
            entries = state.history,
            onFill = { command ->
                state.historyOpen = false
                state.fill(command)
            },
            onRun = { command ->
                state.historyOpen = false
                state.submit(command)
            },
            onForget = { command -> state.history = ShellHistory.forget(context, command) },
            onClear = { state.history = ShellHistory.clear(context) },
            onDismiss = { state.historyOpen = false },
        )
    }

    if (state.libraryOpen) {
        LibrarySheet(
            query = state.libraryQuery,
            onQueryChange = { state.libraryQuery = it },
            onDismiss = { state.libraryOpen = false },
            onPick = { entry ->
                state.libraryOpen = false
                if (ShellCommands.variablesOf(entry.command).isEmpty()) {
                    state.fill(entry.command)
                } else {
                    state.pending = entry
                    state.values = emptyMap()
                }
            },
        )
    }

    state.pending?.let { entry ->
        VariablesDialog(
            command = entry.command,
            values = state.values,
            onValueChange = { name, value -> state.values += (name to value) },
            onPickPackage = { name -> state.packageFor = name },
            onDismiss = {
                state.pending = null
                state.values = emptyMap()
            },
            onConfirm = {
                state.fill(ShellCommands.filled(entry.command, state.values))
                state.pending = null
                state.values = emptyMap()
            },
        )
    }

    state.packageFor?.let { name ->
        PackagePickerDialog(
            title = stringResource(R.string.shell_variables_pick_app),
            installed = state.installed,
            onDismiss = { state.packageFor = null },
        ) { packageName ->
            state.values += (name to packageName)
            state.packageFor = null
        }
    }

    if (state.sheetOpen) BookmarksSheet(state)

    state.pickFor?.let { quick ->
        PackagePickerDialog(
            title = stringResource(quick.label),
            installed = state.installed,
            onDismiss = { state.pickFor = null },
        ) { packageName ->
            state.pickFor = null
            state.fillFromChip(quick, packageName)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarksSheet(state: ShellState) {
    ModalBottomSheet(onDismissRequest = { state.sheetOpen = false }) {
        val bookmarks = state.bookmarks
        val ordered =
            if (state.sortByName) {
                bookmarks.sortedBy { it.name.lowercase() }
            } else {
                bookmarks.sortedByDescending { it.addedAt }
            }

        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.saved),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (bookmarks.size > 1) {
                PillButtonQuiet(onClick = { state.sortByName = !state.sortByName }) {
                    Text(stringResource(if (state.sortByName) R.string.name else R.string.shell_bookmark_sort_newest))
                }
            }
        }

        state.undoable?.let { deleted -> UndoRow(state, deleted) }

        if (ordered.isEmpty()) {
            Text(
                stringResource(R.string.shell_bookmark_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                items(ordered, key = { it.id }) { bookmark -> BookmarkRow(state, bookmark) }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun UndoRow(state: ShellState, deleted: ShellBookmarks.Bookmark) {
    val context = LocalContext.current
    LaunchedEffect(deleted.id) {
        delay(UNDO_WINDOW_MS)
        if (state.undoable?.id == deleted.id) state.undoable = null
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.log_session_deleted, deleted.name),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        PillButtonQuiet(
            onClick = {
                ShellBookmarks.restore(context, deleted)
                state.bookmarks = ShellBookmarks.load(context)
                state.undoable = null
            }
        ) {
            Text(stringResource(R.string.action_undo))
        }
    }
}

@Composable
private fun BookmarkRow(state: ShellState, bookmark: ShellBookmarks.Bookmark) {
    ListItem(
        // Fills rather than runs: a saved command is run deliberately, or with the play button.
        modifier =
            Modifier.clickable {
                state.fill(bookmark.command)
                state.sheetOpen = false
            },
        headlineContent = { Text(bookmark.name) },
        supportingContent = {
            Text(
                bookmark.command,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Row {
                IconAction(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.run)) {
                    state.sheetOpen = false
                    state.submit(bookmark.command)
                }
                IconAction(Icons.Outlined.Edit, contentDescription = stringResource(R.string.rename)) {
                    state.naming = NameRequest.Rename(bookmark)
                }
                IconAction(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete)) {
                    state.deleteBookmark(bookmark)
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

private fun defaultFileName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
    return "shell-$stamp.txt"
}

/** The line holding the current match is marked more strongly, so the counter and the screen agree. */
@Composable
private fun OutputLineText(line: ShellLine, query: String, current: Boolean) {
    val colour =
        when (line.kind) {
            ShellLine.Kind.COMMAND -> MaterialTheme.colorScheme.primary
            ShellLine.Kind.ERROR -> MaterialTheme.colorScheme.error
            ShellLine.Kind.EXIT -> MaterialTheme.colorScheme.error
            ShellLine.Kind.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
            ShellLine.Kind.OUTPUT -> MaterialTheme.colorScheme.onSurface
        }

    if (query.isBlank()) {
        Text(
            text = line.text,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            color = colour,
        )
        return
    }

    val mark = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer
    val onMark = if (current) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer

    val marked = buildAnnotatedString {
        var cursor = 0
        ShellOutput.matchRangesOf(line.text, query).forEach { range ->
            if (range.first > cursor) append(line.text.substring(cursor, range.first))
            withStyle(SpanStyle(background = mark, color = onMark)) {
                append(line.text.substring(range.first, range.last + 1))
            }
            cursor = range.last + 1
        }
        if (cursor < line.text.length) append(line.text.substring(cursor))
    }

    Text(
        text = marked,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        color = colour,
    )
}

@Composable
private fun SuggestionCard(suggestion: ShellSuggestion, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.widthIn(min = 148.dp, max = 288.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                suggestion.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                suggestion.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private sealed interface NameRequest {
    fun initialName(): String

    class Save(val command: String) : NameRequest {
        override fun initialName() = command.substringBefore(' ')
    }

    class Rename(val bookmark: ShellBookmarks.Bookmark) : NameRequest {
        override fun initialName() = bookmark.name
    }
}

@Composable
private fun PackagePickerDialog(
    title: String,
    installed: List<PackageInfo>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val context = LocalContext.current
    val pm = context.packageManager
    var query by remember { mutableStateOf("") }
    val loading = installed.isEmpty()
    val apps = remember(installed) { installed.sortedBy { appLabel(pm, it).lowercase() } }

    val shown =
        remember(apps, query) {
            val q = query.trim()
            if (q.isEmpty()) {
                apps
            } else {
                apps.filter {
                    appLabel(pm, it).contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
                }
            }
        }

    CancelDialog(title, onDismiss = onDismiss) {
        Column {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.search_apps)) },
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(8.dp))
            when {
                loading ->
                    Box(
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingIndicator()
                    }

                shown.isEmpty() ->
                    Text(
                        stringResource(R.string.apps_no_match),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )

                else ->
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(shown, key = { it.rowKey() }) { pi ->
                            ListItem(
                                modifier = Modifier.clickable { onPick(pi.packageName) },
                                leadingContent = { AppIcon(pi) },
                                headlineContent = { Text(appLabel(pm, pi)) },
                                supportingContent = {
                                    Text(
                                        pi.packageName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }
                    }
            }
        }
    }
}
