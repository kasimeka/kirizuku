package moe.shizuku.manager.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.CatalogEntry
import moe.shizuku.manager.ext.store.ExtensionCatalog
import moe.shizuku.manager.ext.store.ExtensionChannel
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.InstallResult
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.CustomTabsHelper

/** Discovers community and official Lua extensions from GitHub repos tagged `kirizuku-extensions`. */
@Composable
fun DiscoverExtensionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var refresh by remember { mutableIntStateOf(0) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<CatalogEntry>>(emptyList()) }
    var installedById by remember { mutableStateOf<Map<String, InstalledExtension>>(emptyMap()) }
    var installedRefresh by remember { mutableIntStateOf(0) }
    var downloadingKey by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<CatalogEntry?>(null) }
    var pendingInstall by remember { mutableStateOf<PendingExtensionInstall?>(null) }

    LaunchedEffect(installedRefresh, refresh) {
        installedById =
            withContext(Dispatchers.IO) {
                ExtensionHost.store(context).listEffective().associateBy { it.manifest.id.value }
            }
    }

    LaunchedEffect(refresh) {
        loading = true
        error = null
        val result = runCatching { ExtensionCatalog.discover() }
        result.onSuccess { entries = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
        loading = false
    }

    val query = searchQuery.trim().lowercase()
    val filtered =
        remember(entries, query) {
            if (query.isEmpty()) entries
            else {
                entries.filter { entry ->
                    entry.name.lowercase().contains(query) ||
                        entry.moduleId.lowercase().contains(query) ||
                        entry.repoFullName.lowercase().contains(query) ||
                        entry.description.lowercase().contains(query)
                }
            }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title =
                if (searchOpen) {
                    BarTitle.Search(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        hint = stringResource(R.string.ext_discover_title),
                    )
                } else {
                    BarTitle.Text(stringResource(R.string.ext_discover_title))
                },
            navigation =
                BarNavigation.Back(
                    onClick = {
                        if (searchOpen) {
                            searchOpen = false
                            searchQuery = ""
                        } else {
                            onBack()
                        }
                    }
                ),
            actions = {
                if (searchOpen) {
                    IconAction(
                        icon = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.shell_search_close),
                    ) {
                        searchOpen = false
                        searchQuery = ""
                    }
                } else {
                    IconAction(
                        icon = Icons.Outlined.Search,
                        contentDescription = stringResource(R.string.shell_search),
                    ) {
                        searchOpen = true
                    }
                    IconAction(
                        icon = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.device_refresh),
                    ) {
                        refresh++
                    }
                }
            },
        )

        ScrollingList(
            bottomPadding = 0.dp,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            spacing = 13.dp,
        ) {
            item(key = "discover-note") {
                Text(
                    text = stringResource(R.string.ext_discover_note, ExtensionCatalog.PRIMARY_TOPIC),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when {
                loading -> {
                    item(key = "discover-loading") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }
                error != null -> {
                    item(key = "discover-error") {
                        SegmentedCard {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.ext_discover_error, error.orEmpty()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                PillButtonQuiet(onClick = { refresh++ }) {
                                    Text(stringResource(R.string.retry))
                                }
                            }
                        }
                    }
                }
                filtered.isEmpty() -> {
                    item(key = "discover-empty") {
                        EmptyMessage(stringResource(R.string.ext_discover_empty, ExtensionCatalog.PRIMARY_TOPIC))
                    }
                }
                else -> {
                    items(filtered, key = { "${it.repoFullName}:${it.moduleId}" }) { entry ->
                        val itemKey = "${entry.repoFullName}:${entry.moduleId}"
                        val busy = downloadingKey == itemKey
                        val installed = installedById[entry.moduleId]
                        val isHiddenBuiltIn = installed != null && installed.hidden
                        val hasUpdate =
                            installed != null &&
                                !installed.hidden &&
                                entry.version.isNotBlank() &&
                                ExtensionCatalog.isNewerVersion(entry.version, installed.manifest.version)
                        val isUpToDate = installed != null && !installed.hidden && !hasUpdate
                        SegmentedCard {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.name, style = MaterialTheme.typography.titleMedium)
                                        val versionSuffix =
                                            entry.version.takeIf { it.isNotBlank() }?.let { " · v$it" }.orEmpty()
                                        Text(
                                            "${entry.repoFullName}$versionSuffix",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            Icons.Outlined.StarBorder,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            entry.stars.toString(),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (entry.description.isNotBlank()) {
                                    Text(
                                        entry.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (entry.htmlUrl.isNotBlank()) {
                                        IconAction(
                                            icon = Icons.Outlined.OpenInNew,
                                            contentDescription = stringResource(R.string.ext_discover_open_repo),
                                        ) {
                                            CustomTabsHelper.launchUrlOrCopy(context, entry.htmlUrl)
                                        }
                                    }
                                    when {
                                        isUpToDate -> {
                                            PillButtonQuiet(enabled = false, onClick = {}) {
                                                Text(stringResource(R.string.installed))
                                            }
                                        }
                                        isHiddenBuiltIn -> {
                                            PillButton(
                                                onClick = {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            ExtensionHost.addBuiltIn(context, installed)
                                                        }
                                                        installedRefresh++
                                                    }
                                                }
                                            ) {
                                                Text(stringResource(R.string.ext_add))
                                            }
                                        }
                                        else -> {
                                            PillButton(
                                                enabled = !busy,
                                                onClick = { choosing = entry },
                                            ) {
                                                Text(
                                                    stringResource(
                                                        when {
                                                            busy -> R.string.ext_discover_downloading
                                                            hasUpdate -> R.string.update
                                                            else -> R.string.install
                                                        }
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun download(entry: CatalogEntry, channel: ExtensionChannel) {
        downloadingKey = "${entry.repoFullName}:${entry.moduleId}"
        scope.launch {
            val source = ExtensionCatalog.find(entry.repoFullName, entry.moduleId, channel)
            val problem =
                if (source == null) {
                    resources.getString(R.string.ext_discover_no_asset)
                } else {
                    when (val read = PendingExtensionInstall.download(context, source)) {
                        is PendingExtensionInstall.Read.Ready -> {
                            pendingInstall = read.install
                            null
                        }
                        is PendingExtensionInstall.Read.Failed ->
                            resources.getString(R.string.ext_install_failed, read.reason)
                    }
                }
            downloadingKey = null
            problem?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        }
    }

    choosing?.let { entry ->
        ChannelDialog(
            entry = entry,
            onDismiss = { choosing = null },
            onChoose = { channel ->
                choosing = null
                download(entry, channel)
            },
        )
    }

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
                            installedRefresh++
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
private fun ChannelDialog(entry: CatalogEntry, onDismiss: () -> Unit, onChoose: (ExtensionChannel) -> Unit) {
    CancelDialog(title = stringResource(R.string.ext_channel_title, entry.name), onDismiss = onDismiss) {
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.ext_channel_releases)) },
                    supportingContent = entry.version.takeIf { it.isNotBlank() }?.let { { Text("v$it") } },
                    onClick = { onChoose(ExtensionChannel.RELEASES) },
                )
            }
            item {
                SegmentedListItem(
                    headlineContent = { Text(stringResource(R.string.ext_channel_head)) },
                    supportingContent = { Text(stringResource(R.string.ext_channel_head_desc, entry.repoFullName)) },
                    onClick = { onChoose(ExtensionChannel.HEAD) },
                )
            }
        }
    }
}
