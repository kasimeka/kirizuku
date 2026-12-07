package moe.shizuku.manager.ui.screen

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Wysiwyg
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.module.AdbModule
import moe.shizuku.manager.module.AdbModuleManager
import moe.shizuku.manager.module.ModuleAccessMode
import moe.shizuku.manager.module.ModuleActionResult
import moe.shizuku.manager.module.ModuleCatalog
import moe.shizuku.manager.module.ModuleCommandRequest
import moe.shizuku.manager.module.ModuleInstallException
import moe.shizuku.manager.module.ModuleInstallProblem
import moe.shizuku.manager.module.ModuleServices
import moe.shizuku.manager.module.ModuleSettings
import moe.shizuku.manager.module.ModuleUpdate
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.RefreshBox
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.TelevisionRefreshButton
import moe.shizuku.manager.ui.component.cardOutlineBorder
import moe.shizuku.manager.ui.component.televisionEnterOnRight
import moe.shizuku.manager.ui.component.televisionFocusShape
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch

/** What takes the whole tab instead of the module list. */
private sealed interface ModulesPage {
    data object List : ModulesPage

    data class WebUi(val module: AdbModule) : ModulesPage

    data class Action(val module: AdbModule) : ModulesPage

    data object Catalog : ModulesPage
}

private class ModulesState(private val context: Context, private val scope: CoroutineScope) {
    var modules by mutableStateOf<List<AdbModule>>(emptyList())
    var updates by mutableStateOf<Map<String, ModuleUpdate>>(emptyMap())
    var query by mutableStateOf("")
    var searching by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var sortDialog by mutableStateOf(false)
    var sort by mutableStateOf(ModuleSort.load())
    var busy by mutableStateOf(false)
    // Two reads of the same module are equal objects, so a real re-read looks unchanged to Compose; counting reads
    // keys the list on them.
    var reads by mutableIntStateOf(0)
    var page by mutableStateOf<ModulesPage>(ModulesPage.List)
    var installDialog by mutableStateOf(false)
    var tuneDialog by mutableStateOf(false)

    var fullAccess by mutableStateOf(ModuleSettings.accessMode == ModuleAccessMode.FULL)
    var backgroundAllowed by mutableStateOf(ModuleSettings.allowsBackground)
    var expanded by mutableStateOf<Set<String>>(emptySet())

    // Cards whose Trust action has been long-pressed into view.
    var trustRevealed by mutableStateOf<Set<String>>(emptySet())
    var pendingTrust by mutableStateOf<AdbModule?>(null)

    var pendingCommand by mutableStateOf<ModuleCommandRequest?>(null)
    private var approval by mutableStateOf<CompletableDeferred<Boolean>?>(null)

    var result by mutableStateOf<ModuleActionResult?>(null)
    var resultTitle by mutableStateOf("")
    var errorRes by mutableStateOf<Int?>(null)
    var pendingDelete by mutableStateOf<AdbModule?>(null)
    var running by mutableStateOf<Set<String>>(emptySet())

    /** Running services are asked of the processes, so one started before this screen opened still shows Stop. */
    private suspend fun refreshNow() {
        val listed = AdbModuleManager.list(context)
        modules = listed
        reads++
        running = listed.filter { ModuleServices.isServiceRunning(it) }.map { it.id }.toSet()
    }

    fun reload() {
        scope.launch { refreshNow() }
    }

    fun refresh() {
        refreshing = true
        scope.launch {
            refreshNow()
            refreshing = false
        }
    }

    /** A trusted module runs without asking; anything else waits for the review dialog, the only place of approval. */
    suspend fun approve(request: ModuleCommandRequest): Boolean {
        if (ModuleSettings.isTrusted(request.module.id)) return true
        val answer = CompletableDeferred<Boolean>()
        approval = answer
        pendingCommand = request
        return answer.await()
    }

    fun answer(approved: Boolean) {
        pendingCommand = null
        approval?.complete(approved)
        approval = null
    }

    fun install(uri: Uri) {
        scope.launch {
            busy = true
            runCatching { AdbModuleManager.install(context, uri) }
                .onFailure { failure ->
                    errorRes =
                        (failure as? ModuleInstallException)?.let { installProblem(it.problem) }
                            ?: R.string.modules_error_install_failed
                }
                .onSuccess { installed ->
                    Toast.makeText(
                            context,
                            context.getString(R.string.catalog_apk_installed, installed.name),
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                }
            busy = false
            reload()
        }
    }

    fun update(manifest: ModuleUpdate) {
        scope.launch {
            busy = true
            runCatching { AdbModuleManager.install(context, ModuleCatalog.download(manifest.zipUrl)) }
                .onFailure { errorRes = R.string.modules_error_install_failed }
            busy = false
            reload()
        }
    }

    fun setEnabled(module: AdbModule, checked: Boolean) {
        if (!AdbModuleManager.setEnabled(module, checked)) {
            errorRes = R.string.modules_error_set_enabled
        }
        reload()
    }

    fun setTrusted(module: AdbModule, trust: Boolean) {
        if (trust) {
            // Trusting silences the review, so it is confirmed first.
            pendingTrust = module
        } else {
            ModuleSettings.setTrusted(module.id, false)
            reload()
        }
    }

    fun toggleService(module: AdbModule) {
        if (module.id in running) {
            ModuleServices.stopService(module)
            running = running - module.id
            return
        }
        scope.launch {
            busy = true
            val started = ModuleServices.startService(module, ::approve)
            busy = false
            if (started.exitCode == 0) {
                running = running + module.id
            } else {
                resultTitle = module.name
                result = started
            }
        }
    }

    fun delete(module: AdbModule) {
        pendingDelete = null
        running = running - module.id
        module.directory.deleteRecursively()
        reload()
    }
}

/**
 * The installed modules, in KernelSU-Next's card design. A module's scripts run as shell through Shizuku, so no command
 * runs without being shown first.
 */
@Composable
fun ModulesScreen(
    bottomPadding: Dp = 0.dp,
    active: Boolean = true,
    onFullscreenChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { ModulesState(context, scope) }

    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active && !loaded) {
            loaded = true
            state.reload()
        }
    }

    LaunchedEffect(state.modules) {
        state.updates =
            state.modules.mapNotNull { module -> AdbModuleManager.checkUpdate(module)?.let { module.id to it } }.toMap()
    }

    // While a page is up a horizontal swipe is its own, so the tab pager stops dragging.
    val page = state.page
    val fullscreen = page != ModulesPage.List
    LaunchedEffect(fullscreen) { onFullscreenChange(fullscreen) }
    DisposableEffect(Unit) { onDispose { onFullscreenChange(false) } }

    // Only while this tab is on screen, so a page left open behind another tab does not take its back gesture.
    BackHandler(enabled = active && fullscreen) { state.page = ModulesPage.List }

    when (page) {
        is ModulesPage.WebUi ->
            ModuleWebUiScreen(
                module = page.module,
                active = active,
                onBack = { state.page = ModulesPage.List },
                onOpenSettings = {
                    state.page = ModulesPage.List
                    state.tuneDialog = true
                },
            )

        is ModulesPage.Action -> ModuleActionScreen(module = page.module, onBack = { state.page = ModulesPage.List })

        ModulesPage.Catalog ->
            ModuleRepoScreen(
                installedKeys = ModuleSettings.installedKeys(state.modules),
                onBack = { state.page = ModulesPage.List },
                onInstalled = {
                    state.page = ModulesPage.List
                    state.reload()
                },
            )

        ModulesPage.List -> ModuleList(state, bottomPadding)
    }
}

@Composable
private fun ModuleList(state: ModulesState, bottomPadding: Dp) {
    val shown =
        remember(state.modules, state.query, state.sort, state.reads) {
            shownModules(state.modules, state.query, state.sort)
        }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) state.install(uri)
        }

    val listState = rememberLazyListState()

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            ModulesTopBar(state)

            if (state.busy) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            RefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = state::refresh,
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding =
                        PaddingValues(
                            start = 16.dp,
                            top = 16.dp,
                            end = 16.dp,
                            bottom = bottomPadding + ListEndRoom,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                text =
                                    stringResource(
                                        if (state.query.isBlank()) R.string.modules_none else R.string.modules_no_match
                                    ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    shown.forEach { module -> item { ModuleListCard(state, module) } }
                }
            }
        }

        if (!LocalWatch.current) {
            FloatingActionButton(
                modifier =
                    Modifier.televisionFocusShape(FloatingActionButtonDefaults.shape)
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = bottomPadding + 16.dp),
                onClick = { state.installDialog = true },
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.install_a_module),
                )
            }

            // Lifted above the install button, which shares the corner.
            ScrollToTopButton(
                listState = listState,
                bottomPadding = bottomPadding,
                modifier = Modifier.align(Alignment.BottomEnd),
                extraBottom = 72.dp,
            )
        }
    }

    ModulesDialogs(state, onPickFile = { picker.launch(arrayOf("*/*")) })
}

/** Room left under the list for the install button. */
private val ListEndRoom = 88.dp

private fun toggled(ids: Set<String>, id: String): Set<String> = if (id in ids) ids - id else ids + id

private fun shownModules(modules: List<AdbModule>, query: String, sort: ModuleSort): List<AdbModule> {
    val matching =
        if (query.isBlank()) {
            modules
        } else {
            modules.filter { module ->
                module.name.contains(query, ignoreCase = true) ||
                    module.id.contains(query, ignoreCase = true) ||
                    module.prop.description?.contains(query, ignoreCase = true) == true
            }
        }
    return matching.sortedWith(sort.order())
}

@Composable
private fun ModuleListCard(state: ModulesState, module: AdbModule) {
    ModuleCard(
        module = module,
        // Passed rather than read in the card: equal module objects would let the card reuse a stale switch state.
        enabled = module.enabled,
        trusted = ModuleSettings.isTrusted(module.id),
        trustRevealed = module.id in state.trustRevealed,
        expanded = module.id in state.expanded,
        serviceRunning = module.id in state.running,
        update = state.updates[module.id],
        onExpandToggle = { state.expanded = toggled(state.expanded, module.id) },
        onEnabledChange = { checked -> state.setEnabled(module, checked) },
        onTrustReveal = {
            state.trustRevealed = toggled(state.trustRevealed, module.id)
            // The action is on the expanded row, so revealing it expands the card.
            if (module.id !in state.expanded) state.expanded += module.id
        },
        onTrustToggle = { trust -> state.setTrusted(module, trust) },
        onRunAction = { state.page = ModulesPage.Action(module) },
        onToggleService = { state.toggleService(module) },
        onOpenWebUi = { state.page = ModulesPage.WebUi(module) },
        onUpdate = state::update,
        onDelete = { state.pendingDelete = module },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModulesTopBar(state: ModulesState) {
    TopAppBar(
        title = {
            if (state.searching) {
                TextField(
                    value = state.query,
                    onValueChange = { state.query = it },
                    modifier = Modifier.fillMaxWidth().televisionTextInput(TextFieldDefaults.shape),
                    placeholder = { Text(stringResource(R.string.modules_search)) },
                    singleLine = true,
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                )
            } else if (!LocalWatch.current) {
                // A watch header with four actions has no width left for a title.
                Text(
                    text = stringResource(R.string.modules),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        windowInsets = watchTopAppBarInsets(),
        actions = {
            TelevisionRefreshButton(state.refreshing, state::refresh)
            if (state.searching) {
                IconAction(Icons.Filled.Close, contentDescription = null) {
                    state.searching = false
                    state.query = ""
                }
            } else {
                ModulesActions(state)
            }
        },
    )
}

@Composable
private fun ModulesActions(state: ModulesState) {
    IconAction(Icons.Outlined.Search, contentDescription = stringResource(R.string.modules_search)) {
        state.searching = true
    }

    SortMenu(state)

    // A watch fits one more icon: install takes it, and the module settings move into the sort menu.
    IconAction(Icons.Filled.Cloud, contentDescription = stringResource(R.string.find_modules)) {
        state.page = ModulesPage.Catalog
    }
    if (LocalWatch.current) {
        IconAction(Icons.Filled.Add, contentDescription = stringResource(R.string.install_a_module)) {
            state.installDialog = true
        }
    } else {
        IconAction(Icons.Outlined.Tune, contentDescription = stringResource(R.string.modules)) {
            state.tuneDialog = true
        }
    }
}

@Composable
private fun SortMenu(state: ModulesState) {
    val sort = state.sort
    IconMenu(
        icon = Icons.Filled.Sort,
        contentDescription = stringResource(R.string.sort),
        expanded = state.sortDialog,
        onExpandedChange = { state.sortDialog = it },
    ) {
        ModuleOrder.entries.forEach { order ->
            SortChoice(order.label, sort.order == order) { state.sort = sort.copy(order = order).saved() }
        }
        SortChoice(R.string.modules_sort_enabled_first, sort.enabledFirst) {
            state.sort = sort.copy(enabledFirst = !sort.enabledFirst).saved()
        }
        SortChoice(R.string.modules_sort_action_first, sort.actionFirst) {
            state.sort = sort.copy(actionFirst = !sort.actionFirst).saved()
        }
        SortChoice(R.string.modules_sort_webui_first, sort.webUiFirst) {
            state.sort = sort.copy(webUiFirst = !sort.webUiFirst).saved()
        }
        if (LocalWatch.current) {
            MenuItem(
                stringResource(R.string.modules_settings_item),
                onClick = {
                    state.sortDialog = false
                    state.tuneDialog = true
                },
            )
        }
    }
}

@Composable
private fun ModulesDialogs(state: ModulesState, onPickFile: () -> Unit) {
    if (state.installDialog) InstallDialog(state, onPickFile)
    if (state.tuneDialog) TuneDialog(state)

    state.pendingCommand?.let { request ->
        CommandReviewDialog(
            request = request,
            onApprove = { trust ->
                if (trust) ModuleSettings.setTrusted(request.module.id, true)
                state.answer(true)
            },
            onReject = { state.answer(false) },
        )
    }

    state.result?.let { actionResult -> ResultDialog(state, actionResult) }

    state.pendingTrust?.let { module ->
        ConfirmDialog(
            title = stringResource(R.string.modules_trust_confirm, module.name),
            message = stringResource(R.string.modules_trust_confirm_message),
            onDismiss = { state.pendingTrust = null },
            onConfirm = {
                state.pendingTrust = null
                ModuleSettings.setTrusted(module.id, true)
                state.reload()
            },
            confirmLabel = stringResource(R.string.modules_trust),
        )
    }

    state.pendingDelete?.let { module ->
        ConfirmDialog(
            title = stringResource(R.string.modules_delete_confirm, module.name),
            message = stringResource(R.string.modules_delete_confirm_message),
            onDismiss = { state.pendingDelete = null },
            onConfirm = { state.delete(module) },
            confirmLabel = stringResource(R.string.delete),
        )
    }

    state.errorRes?.let { messageRes ->
        AppAlertDialog(
            onDismissRequest = { state.errorRes = null },
            title = { Text(stringResource(R.string.error)) },
            text = { Text(stringResource(messageRes)) },
            confirmButton = {
                PillButton(onClick = { state.errorRes = null }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

@Composable
private fun InstallDialog(state: ModulesState, onPickFile: () -> Unit) {
    CancelDialog(stringResource(R.string.install_a_module), onDismiss = { state.installDialog = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ModuleDialogButton(
                icon = Icons.Outlined.FileOpen,
                label = stringResource(R.string.modules_install_from_file),
            ) {
                state.installDialog = false
                onPickFile()
            }
            ModuleDialogButton(
                icon = Icons.Filled.Cloud,
                label = stringResource(R.string.find_modules),
            ) {
                state.installDialog = false
                state.page = ModulesPage.Catalog
            }
        }
    }
}

@Composable
private fun TuneDialog(state: ModulesState) {
    AppAlertDialog(
        onDismissRequest = { state.tuneDialog = false },
        title = { Text(stringResource(R.string.modules)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TuneRow(
                    title = R.string.modules_access_full,
                    summary = R.string.modules_access_full_summary_short,
                    checked = state.fullAccess,
                    onCheckedChange = { checked ->
                        state.fullAccess = checked
                        ModuleSettings.accessMode = if (checked) ModuleAccessMode.FULL else ModuleAccessMode.SAFE
                        if (!checked && state.backgroundAllowed) {
                            state.backgroundAllowed = false
                            ModuleSettings.allowsBackground = false
                        }
                    },
                )
                TuneRow(
                    title = R.string.modules_allow_background,
                    summary = R.string.modules_allow_background_summary_short,
                    checked = state.backgroundAllowed,
                    enabled = state.fullAccess,
                    onCheckedChange = { checked ->
                        state.backgroundAllowed = checked
                        ModuleSettings.allowsBackground = checked
                    },
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            PillButtonQuiet(onClick = { state.tuneDialog = false }) {
                Text(stringResource(android.R.string.ok))
            }
        },
    )
}

@Composable
private fun TuneRow(
    @StringRes title: Int,
    @StringRes summary: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(title), style = MaterialTheme.typography.bodyMedium)
            Text(text = stringResource(summary), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

/** The scrolling body the result and review dialogs share. */
@Composable
private fun ScrollingDialogBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun ResultDialog(state: ModulesState, actionResult: ModuleActionResult) {
    AppAlertDialog(
        onDismissRequest = { state.result = null },
        title = { Text(stringResource(R.string.modules_result_title, state.resultTitle)) },
        text = {
            ScrollingDialogBody {
                Text(
                    text = stringResource(R.string.modules_result_exit, actionResult.exitCode),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = actionResult.combinedOutput,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        confirmButton = {
            PillButton(onClick = { state.result = null }) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

/** The banner sits behind the content at 18% and fades into the surface; a tap expands the card, as theirs does. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModuleCard(
    module: AdbModule,
    enabled: Boolean,
    trusted: Boolean,
    trustRevealed: Boolean,
    expanded: Boolean,
    serviceRunning: Boolean,
    update: ModuleUpdate?,
    onExpandToggle: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onTrustReveal: () -> Unit,
    onTrustToggle: (Boolean) -> Unit,
    onRunAction: () -> Unit,
    onToggleService: () -> Unit,
    onOpenWebUi: () -> Unit,
    onUpdate: (ModuleUpdate) -> Unit,
    onDelete: () -> Unit,
) {
    var bitmap by remember(module.banner) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(module.banner) {
        val banner = module.banner ?: return@LaunchedEffect
        bitmap = runCatching { BitmapFactory.decodeFile(banner.absolutePath)?.asImageBitmap() }.getOrNull()
    }

    Card(
        modifier =
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .televisionEnterOnRight()
                .combinedClickable(
                    onClick = onExpandToggle,
                    onLongClick = onTrustReveal,
                ),
        shape = MaterialTheme.shapes.large,
        border = cardOutlineBorder(),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            bitmap?.let { image ->
                Image(
                    bitmap = image,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize().background(MaterialTheme.colorScheme.surface),
                    contentScale = ContentScale.Crop,
                    alpha = 0.18f,
                )
                Box(
                    modifier =
                        Modifier.matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors =
                                        listOf(
                                            MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                        )
                                )
                            )
                )
            }

            Column(modifier = Modifier.padding(22.dp, 18.dp, 22.dp, 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = module.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        listOf(
                                stringResource(R.string.modules_card_version, module.prop.version ?: "-"),
                                stringResource(R.string.modules_card_author, module.prop.author ?: "-"),
                                stringResource(R.string.modules_card_id, module.id),
                            )
                            .forEach { Text(text = it, style = MaterialTheme.typography.bodySmall) }
                    }

                    Switch(
                        checked = enabled,
                        onCheckedChange = onEnabledChange,
                    )
                }

                ModuleChips(module, enabled, trusted, serviceRunning, update)

                Spacer(modifier = Modifier.height(2.dp))

                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn() + expandVertically(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    ModuleActions(
                        module = module,
                        trusted = trusted,
                        trustRevealed = trustRevealed,
                        serviceRunning = serviceRunning,
                        update = update,
                        onTrustToggle = onTrustToggle,
                        onRunAction = onRunAction,
                        onToggleService = onToggleService,
                        onOpenWebUi = onOpenWebUi,
                        onUpdate = onUpdate,
                        onDelete = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModuleChips(
    module: AdbModule,
    enabled: Boolean,
    trusted: Boolean,
    serviceRunning: Boolean,
    update: ModuleUpdate?,
) {
    Row(
        modifier = Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The size is the one fact about the module itself, so it alone is in the accent colour.
        ModuleChip(
            text = formatSize(module.sizeBytes),
            container = MaterialTheme.colorScheme.primary,
            content = MaterialTheme.colorScheme.onPrimary,
        )
        if (trusted) {
            ModuleChip(text = stringResource(R.string.modules_full_trust))
        }
        if (!enabled) {
            ModuleChip(
                text = stringResource(R.string.disabled),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        if (module.hasWebUi) {
            ModuleChip(text = stringResource(R.string.modules_web_ui_short))
        }
        if (module.hasAction) {
            ModuleChip(text = stringResource(R.string.action))
        }
        if (module.hasService) {
            ModuleChip(text = stringResource(if (serviceRunning) R.string.running else R.string.service))
        }
        update?.let {
            ModuleChip(
                text = stringResource(R.string.module_update_available),
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

private class CompactAction(val icon: ImageVector, val label: String, val showLabel: Boolean, val onClick: () -> Unit)

@Composable
private fun RowScope.CompactActions(actions: List<CompactAction>) {
    actions.forEach { action ->
        ModuleCompactButton(
            icon = action.icon,
            label = action.label,
            showLabel = action.showLabel,
            onClick = action.onClick,
        )
        Spacer(modifier = Modifier.weight(ACTION_GAP_WEIGHT, true))
    }
}

/** Their action row: compact tonal buttons, words only where there is room. */
@Composable
private fun ModuleActions(
    module: AdbModule,
    trusted: Boolean,
    trustRevealed: Boolean,
    serviceRunning: Boolean,
    update: ModuleUpdate?,
    onTrustToggle: (Boolean) -> Unit,
    onRunAction: () -> Unit,
    onToggleService: () -> Unit,
    onOpenWebUi: () -> Unit,
    onUpdate: (ModuleUpdate) -> Unit,
    onDelete: () -> Unit,
) {
    val leading =
        listOfNotNull(
            // Action keeps its word: it is the one thing on the row worth naming.
            CompactAction(Icons.Outlined.Terminal, stringResource(R.string.action), true, onRunAction).takeIf {
                module.hasAction
            },
            CompactAction(
                    Icons.Outlined.Stop,
                    stringResource(
                        if (serviceRunning) R.string.modules_service_stop else R.string.modules_service_start
                    ),
                    !module.hasAction && !module.hasWebUi,
                    onToggleService,
                )
                .takeIf { module.hasService },
            CompactAction(
                    Icons.AutoMirrored.Outlined.Wysiwyg,
                    stringResource(R.string.modules_web_ui_short),
                    !module.hasAction && !module.hasService,
                    onOpenWebUi,
                )
                .takeIf { module.hasWebUi },
            CompactAction(
                    Icons.Outlined.VerifiedUser,
                    stringResource(if (trusted) R.string.modules_untrust else R.string.modules_trust),
                    true,
                ) {
                    onTrustToggle(!trusted)
                }
                .takeIf { trustRevealed },
        )
    val updateAction = update?.let { manifest ->
        CompactAction(
            Icons.Outlined.Download,
            stringResource(R.string.update),
            !module.hasAction && !module.hasWebUi && !module.hasService,
        ) {
            onUpdate(manifest)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactActions(leading)
        Spacer(modifier = Modifier.weight(1f, true))
        CompactActions(listOfNotNull(updateAction))
        ModuleCompactButton(
            icon = Icons.Outlined.DeleteForever,
            label = stringResource(R.string.delete),
            showLabel = false,
            onClick = onDelete,
        )
    }
}

/** A 52 by 32 tonal button with a 20dp icon. */
@Composable
private fun ModuleCompactButton(
    icon: ImageVector,
    label: String,
    showLabel: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        modifier = Modifier.defaultMinSize(52.dp, 32.dp),
        onClick = onClick,
        contentPadding = ButtonDefaults.TextButtonContentPadding,
    ) {
        Icon(modifier = Modifier.size(20.dp), imageVector = icon, contentDescription = label)
        if (showLabel) {
            Text(
                modifier = Modifier.padding(start = 7.dp),
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ModuleDialogButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        contentPadding = ButtonDefaults.TextButtonContentPadding,
    ) {
        Icon(modifier = Modifier.size(20.dp), imageVector = icon, contentDescription = null)
        Text(
            modifier = Modifier.padding(start = 8.dp),
            text = label,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun ModuleChip(
    text: String,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private const val ACTION_GAP_WEIGHT = 0.1f

private const val BYTES_PER_KB = 1024.0

private const val TENTHS = 10.0

/** One decimal, cut rather than rounded, as their card writes it. */
private fun formatSize(size: Long): String {
    if (size <= 0) return "0 B"

    val kb = size / BYTES_PER_KB
    if (kb < BYTES_PER_KB) return "${oneDecimal(kb)} KB"

    return "${oneDecimal(kb / BYTES_PER_KB)} MB"
}

private fun oneDecimal(value: Double): Double = (value * TENTHS).toLong() / TENTHS

internal fun installProblem(problem: ModuleInstallProblem): Int =
    when (problem) {
        ModuleInstallProblem.NOT_A_MODULE -> R.string.modules_error_not_a_module
        ModuleInstallProblem.UNSAFE_PATH -> R.string.modules_error_unsafe_path
        ModuleInstallProblem.TOO_MANY_ENTRIES -> R.string.modules_error_too_many_entries
        ModuleInstallProblem.TOO_LARGE -> R.string.modules_error_too_large
        ModuleInstallProblem.SCRIPT_TOO_LARGE -> R.string.modules_error_script_too_large
    }

private enum class ModuleOrder(val key: String, @param:StringRes val label: Int) {
    A_TO_Z(ModuleSettings.SORT_A_TO_Z, R.string.modules_sort_a_to_z),
    Z_TO_A(ModuleSettings.SORT_Z_TO_A, R.string.modules_sort_z_to_a),
    SIZE_LOW_TO_HIGH(ModuleSettings.SORT_SIZE_LOW_TO_HIGH, R.string.modules_sort_size_low_to_high),
    SIZE_HIGH_TO_LOW(ModuleSettings.SORT_SIZE_HIGH_TO_LOW, R.string.modules_sort_size_high_to_low),
}

/** Kept under KernelSU-Next's own key names, so the choices mean the same in both apps. */
private data class ModuleSort(
    val order: ModuleOrder,
    val enabledFirst: Boolean,
    val actionFirst: Boolean,
    val webUiFirst: Boolean,
) {
    fun order(): Comparator<AdbModule> {
        val byDirection =
            when (order) {
                ModuleOrder.Z_TO_A -> compareByDescending<AdbModule> { it.name.lowercase() }
                ModuleOrder.SIZE_LOW_TO_HIGH -> compareBy { it.sizeBytes }
                ModuleOrder.SIZE_HIGH_TO_LOW -> compareByDescending { it.sizeBytes }
                ModuleOrder.A_TO_Z -> compareBy { it.name.lowercase() }
            }

        return compareByDescending<AdbModule> { enabledFirst && it.enabled }
            .thenByDescending { actionFirst && it.hasAction }
            .thenByDescending { webUiFirst && it.hasWebUi }
            .then(byDirection)
    }

    fun saved(): ModuleSort {
        ModuleOrder.entries.forEach { ModuleSettings.setSortFlag(it.key, it == order) }
        ModuleSettings.setSortFlag(ModuleSettings.SORT_ENABLED_FIRST, enabledFirst)
        ModuleSettings.setSortFlag(ModuleSettings.SORT_ACTION_FIRST, actionFirst)
        ModuleSettings.setSortFlag(ModuleSettings.SORT_WEBUI_FIRST, webUiFirst)

        return this
    }

    companion object {
        /** The stored flags, in the order that decides between them when more than one is set. */
        private val precedence = listOf(ModuleOrder.Z_TO_A, ModuleOrder.SIZE_LOW_TO_HIGH, ModuleOrder.SIZE_HIGH_TO_LOW)

        fun load(): ModuleSort =
            ModuleSort(
                order = precedence.firstOrNull { ModuleSettings.sortFlag(it.key) } ?: ModuleOrder.A_TO_Z,
                enabledFirst = ModuleSettings.sortFlag(ModuleSettings.SORT_ENABLED_FIRST),
                actionFirst = ModuleSettings.sortFlag(ModuleSettings.SORT_ACTION_FIRST),
                webUiFirst = ModuleSettings.sortFlag(ModuleSettings.SORT_WEBUI_FIRST),
            )
    }
}

@Composable
private fun SortChoice(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        trailingIcon = { Checkbox(checked = selected, onCheckedChange = null) },
        onClick = onClick,
    )
}

/**
 * The command exactly as the shell will get it, with no summary to nod at. The trust box approves nothing by itself:
 * the command still waits for the button.
 */
@Composable
fun CommandReviewDialog(
    request: ModuleCommandRequest,
    onApprove: (trustModule: Boolean) -> Unit,
    onReject: () -> Unit,
) {
    var trustModule by remember(request) { mutableStateOf(false) }

    ConfirmDialog(
        title = stringResource(R.string.modules_review_title),
        onDismiss = onReject,
        onConfirm = { onApprove(trustModule) },
        confirmLabel = stringResource(R.string.modules_review_approve),
    ) {
        ScrollingDialogBody {
            Text(
                text = stringResource(R.string.modules_review_message, request.module.name),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = request.command,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { trustModule = !trustModule }
                        .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = trustModule, onCheckedChange = null)
                Text(
                    text = stringResource(R.string.modules_review_trust, request.module.name),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
