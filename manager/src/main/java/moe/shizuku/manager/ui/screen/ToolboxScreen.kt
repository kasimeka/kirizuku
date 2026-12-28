package moe.shizuku.manager.ui.screen

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.DownloadedPackage
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ext.store.ExtensionTrack
import moe.shizuku.manager.ext.store.InstallResult
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.ui.Destination
import moe.shizuku.manager.ui.component.BarSearchToggle
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.RowSwitch
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.selection.SelectionCard
import moe.shizuku.manager.ui.selection.SelectionTopBar
import moe.shizuku.manager.ui.selection.rememberSelection
import moe.shizuku.manager.ui.selection.selectionClicks
import moe.shizuku.manager.ui.televisionReturnFocus

private val ActiveDotSize = 10.dp

/** Unified Toolbox & Lua Extensions launcher. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolboxScreen(
    bottomPadding: Dp,
    active: Boolean = true,
    onOpenExtension: (ExtensionToolboxItem) -> Unit = {},
    onManageExtensions: () -> Unit = {},
    onDiscoverExtensions: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var activeKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var luaItems by remember { mutableStateOf<List<ExtensionToolboxItem>>(emptyList()) }
    val selection = rememberSelection<ExtensionId>()
    val updates = remember { ExtensionUpdatesState() }
    var removing by remember { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var checkingUpdates by remember { mutableStateOf(false) }
    var pendingInstall by remember { mutableStateOf<PendingExtensionInstall?>(null) }

    val installPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val (fileName, bytes) =
                    withContext(Dispatchers.IO) {
                        val name = queryDisplayName(context, uri) ?: "extension.zip"
                        val data =
                            try {
                                context.contentResolver.openInputStream(uri)?.use {
                                    ExtensionStore.readBounded(it, ExtensionStore.ARCHIVE_BYTES_MAX)
                                }
                            } catch (_: IOException) {
                                null
                            } catch (_: SecurityException) {
                                null
                            }
                        name to data
                    }
                if (bytes == null) {
                    Toast.makeText(
                            context,
                            resources.getString(R.string.ext_install_failed, "unreadable file"),
                            Toast.LENGTH_LONG,
                        )
                        .show()
                    return@launch
                }
                val content = DownloadedPackage(fileName, bytes, ExtensionTrack.Releases)
                when (val read = PendingExtensionInstall.read(context, content)) {
                    is PendingExtensionInstall.Read.Ready -> pendingInstall = read.install
                    is PendingExtensionInstall.Read.Failed ->
                        Toast.makeText(
                                context,
                                resources.getString(R.string.ext_install_failed, read.reason),
                                Toast.LENGTH_LONG,
                            )
                            .show()
                }
            }
        }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (active) refresh++
    }
    LaunchedEffect(active, refresh) {
        if (!active) {
            selection.clear()
            return@LaunchedEffect
        }
        val loadedLua =
            withContext(Dispatchers.IO) {
                ExtensionHost.listToolboxItems(context).filter { it.isSupported() }
            }
        val activeSet =
            withContext(Dispatchers.IO) {
                buildSet {
                    loadedLua.forEach { if (it.extension.enabled && it.isActive()) add(it.route) }
                }
            }
        luaItems = loadedLua
        selection.retain(loadedLua.map { it.extension.manifest.id }.toSet())
        activeKeys = activeSet
    }

    val rows =
        luaItems
            .filter { it.extension.matches(query) }
            .map { it to it.title }
            .sortedBy { (_, label) -> label.lowercase() }

    val shown = rows.map { (item, _) -> item.extension }
    val shownIds = shown.map { it.manifest.id }

    fun selected(): List<InstalledExtension> {
        val ids = selection.targets(shownIds).toSet()
        return shown.filter { it.manifest.id in ids }
    }

    fun change(action: (InstalledExtension) -> Unit) {
        val targets = selected()
        selection.clear()
        scope.launch {
            withContext(Dispatchers.IO) { targets.forEach(action) }
            refresh++
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (selection.active) {
            SelectionTopBar(selection, shownIds) {
                ExtensionSelectionActions(
                    checkingUpdates = checkingUpdates,
                    onCheckUpdates = {
                        checkingUpdates = true
                        scope.launch {
                            updates.check(context, selected())
                            checkingUpdates = false
                        }
                    },
                    onUninstall = { removing = selected() },
                    onSetEnabled = { enabled ->
                        change { ExtensionHost.setExtensionEnabled(context, it, enabled) }
                    },
                )
            }
        } else
            ScreenTopBar(
                title = BarTitle.Text(stringResource(R.string.tab_toolbox)),
                watchSearch =
                    BarSearchToggle(
                        open = searchOpen,
                        onOpenChange = {
                            searchOpen = it
                            if (!it) query = ""
                        },
                        contentDescription = stringResource(R.string.ext_search),
                    ),
                actions = {
                    IconAction(
                        icon = Icons.Outlined.Storefront,
                        contentDescription = stringResource(R.string.ext_discover_title),
                    ) {
                        onDiscoverExtensions()
                    }
                    IconAction(
                        icon = Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.ext_manage),
                    ) {
                        onManageExtensions()
                    }
                    IconAction(
                        icon = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.ext_install),
                    ) {
                        installPicker.launch(arrayOf("*/*"))
                    }
                },
            )

        ListSearch(
            query = query,
            onQueryChange = { query = it },
            hint = stringResource(R.string.ext_search),
            watchOpen = searchOpen,
        )

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
            spacing = 13.dp,
        ) {
            if (rows.isEmpty() && query.isNotBlank()) {
                item(key = "no-match") { EmptyMessage(stringResource(R.string.ext_no_match)) }
            }
            item(key = "lua-modules-header") {
                Text(
                    text = stringResource(R.string.ext_modules_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            items(rows, key = { (item, _) -> item.route }) { (item, label) ->
                val ext = item.extension
                val open = {
                    if (!ext.enabled) {
                        Toast.makeText(
                                context,
                                resources.getString(R.string.ext_module_disabled_toast),
                                Toast.LENGTH_SHORT,
                            )
                            .show()
                    } else if (!ext.manifest.hasUi) {
                        Toast.makeText(
                                context,
                                resources.getString(R.string.ext_module_background_toast),
                                Toast.LENGTH_SHORT,
                            )
                            .show()
                    } else {
                        onOpenExtension(item)
                    }
                }
                SelectionCard(selected = selection.isSelected(ext.manifest.id)) {
                    SegmentedListItem(
                        modifier =
                            Modifier.televisionReturnFocus(Destination.Extension(item))
                                .selectionClicks(selection, ext.manifest.id, open),
                        focusableOnTelevision = false,
                        centerSlots = true,
                        leadingContent = {
                            Box {
                                FeaturePlateIcon(item.icon)
                                if (ext.enabled && item.route in activeKeys) {
                                    Box(
                                        modifier =
                                            Modifier.align(Alignment.BottomEnd)
                                                .offset(x = 2.dp, y = 2.dp)
                                                .size(ActiveDotSize)
                                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                                    )
                                }
                            }
                        },
                        headlineContent = { Text(label) },
                        supportingContent =
                            when {
                                !ext.enabled -> {
                                    { Text(stringResource(R.string.ext_module_unloaded)) }
                                }
                                !ext.manifest.hasUi -> {
                                    {
                                        val desc = ext.manifest.description
                                        val bg = stringResource(R.string.ext_module_background)
                                        Text(if (desc.isNotBlank()) "$bg · $desc" else bg)
                                    }
                                }
                                else -> {
                                    {
                                        val desc = ext.manifest.description
                                        Text(desc.ifBlank { stringResource(R.string.ext_module_badge) })
                                    }
                                }
                            },
                        trailingContent = {
                            if (selection.active) {
                                Checkbox(checked = selection.isSelected(ext.manifest.id), onCheckedChange = null)
                            } else {
                                RowSwitch(
                                    checked = ext.enabled,
                                    enabled = true,
                                    onCheckedChange = { enabled ->
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                ExtensionHost.setExtensionEnabled(context, ext, enabled)
                                            }
                                            refresh++
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    if (removing.isNotEmpty()) {
        ConfirmDialog(
            title = pluralStringResource(R.plurals.ext_uninstall_title, removing.size, removing.size),
            confirmLabel = stringResource(R.string.uninstall),
            onDismiss = { removing = emptyList() },
            onConfirm = {
                removing = emptyList()
                change { ExtensionHost.removeExtension(context, it) }
            },
        ) {
            Text(stringResource(R.string.ext_uninstall_message))
        }
    }
    ExtensionUpdateDialogs(
        updates,
        onInstalled = {
            selection.clear()
            refresh++
        },
    )

    pendingInstall?.let { pending ->
        CapabilityReviewDialog(
            manifest = pending.manifest,
            onDismiss = { pendingInstall = null },
            onConfirm = { parts ->
                pendingInstall = null
                scope.launch {
                    when (val result = pending.install(context, parts)) {
                        is InstallResult.Ok -> {
                            Toast.makeText(
                                    context,
                                    resources.getString(R.string.ext_installed, result.manifest.name),
                                    Toast.LENGTH_SHORT,
                                )
                                .show()
                            refresh++
                        }
                        is InstallResult.Err ->
                            Toast.makeText(
                                    context,
                                    resources.getString(R.string.ext_install_failed, result.reason),
                                    Toast.LENGTH_LONG,
                                )
                                .show()
                    }
                }
            },
        )
    }
}

@Composable
private fun ExtensionSelectionActions(
    checkingUpdates: Boolean,
    onCheckUpdates: () -> Unit,
    onUninstall: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    IconAction(
        icon = Icons.Outlined.Refresh,
        contentDescription = stringResource(R.string.ext_check_updates),
        enabled = !checkingUpdates,
        onClick = onCheckUpdates,
    )
    IconAction(
        icon = Icons.Outlined.Delete,
        contentDescription = stringResource(R.string.uninstall),
        onClick = onUninstall,
    )
    IconMenu(
        Icons.Filled.MoreVert,
        contentDescription = stringResource(R.string.more_options),
        expanded = menuOpen,
        onExpandedChange = { menuOpen = it },
    ) {
        listOf(R.string.ext_turn_on to true, R.string.turn_off to false).forEach { (label, enabled) ->
            MenuItem(
                stringResource(label),
                onClick = {
                    menuOpen = false
                    onSetEnabled(enabled)
                },
            )
        }
    }
}
