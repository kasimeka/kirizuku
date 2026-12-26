package moe.shizuku.manager.ui.screen

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.FilterChip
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.app.AppChange
import moe.shizuku.manager.ext.app.ExtensionAppState
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.RiskLevel
import moe.shizuku.manager.ext.cap.shownLabel
import moe.shizuku.manager.ext.cap.shownSummary
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionCatalog
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.RowSwitch
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.utils.CustomTabsHelper

internal data class PendingExtensionInstall(
    val fileName: String,
    val bytes: ByteArray,
    val manifest: ExtensionManifest,
    val sourceRepo: String? = null,
)

private enum class ExtensionFilter(val label: String) {
    INSTALLED("Installed"),
    BUILT_IN("Built-in"),
    CUSTOM("Custom"),
    AVAILABLE("Available"),
}

/** Full-screen Material 3 Expressive manager for built-in, optional, and custom Lua extensions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManageExtensionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var refresh by remember { mutableIntStateOf(0) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ExtensionFilter.INSTALLED) }
    var allExtensions by remember { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var extensionGrants by remember { mutableStateOf<Map<String, Map<Capability, ExtensionGrant>>>(emptyMap()) }
    var installedApps by remember { mutableStateOf<Set<ExtensionId>>(emptySet()) }
    var guideDialogOpen by remember { mutableStateOf(false) }
    var checkingUpdates by remember { mutableStateOf(false) }
    val updates = remember { ExtensionUpdatesState() }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) {
        val (loaded, grants, apps) =
            withContext(Dispatchers.IO) {
                val items = ExtensionHost.store(context).listEffective()
                val perms = ExtensionHost.permissions(context)
                Triple(
                    items,
                    items.associate { ext -> ext.manifest.id.value to perms.listGrants(ext.manifest.id) },
                    items
                        .map { it.manifest }
                        .filter { ExtensionApps.state(context, it) != ExtensionAppState.ABSENT }
                        .mapTo(HashSet()) { it.id },
                )
            }
        allExtensions = loaded
        extensionGrants = grants
        installedApps = apps
    }

    val query = searchQuery.trim().lowercase()
    val filtered =
        remember(allExtensions, filter, query) {
            allExtensions.filter { ext ->
                val matchesFilter =
                    when (filter) {
                        ExtensionFilter.INSTALLED -> !ext.hidden
                        ExtensionFilter.BUILT_IN -> ext.builtIn && !ext.hidden
                        ExtensionFilter.CUSTOM -> !ext.builtIn && !ext.hidden
                        ExtensionFilter.AVAILABLE -> ext.hidden
                    }
                val matchesQuery =
                    query.isEmpty() ||
                        ext.manifest.name.lowercase().contains(query) ||
                        ext.manifest.id.value.lowercase().contains(query) ||
                        ext.manifest.description.lowercase().contains(query)
                matchesFilter && matchesQuery
            }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title =
                if (searchOpen) {
                    BarTitle.Search(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        hint = stringResource(R.string.ext_manage),
                    )
                } else {
                    BarTitle.Text(stringResource(R.string.ext_manage))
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
                        icon = Icons.Outlined.SystemUpdate,
                        contentDescription = stringResource(R.string.ext_check_updates),
                        enabled = !checkingUpdates,
                    ) {
                        checkingUpdates = true
                        scope.launch {
                            val check = ExtensionCatalog.checkUpdates(allExtensions)
                            checkingUpdates = false
                            if (check.updates.isEmpty()) {
                                Toast.makeText(
                                        context,
                                        resources.getString(
                                            if (check.unanswered > 0) R.string.update_check_failed
                                            else R.string.ext_updates_none
                                        ),
                                        Toast.LENGTH_SHORT,
                                    )
                                    .show()
                            } else {
                                updates.offer(check.updates)
                            }
                        }
                    }
                    IconAction(
                        icon = Icons.Outlined.MenuBook,
                        contentDescription = stringResource(R.string.ext_guide_title),
                    ) {
                        guideDialogOpen = true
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
            item(key = "manage-note") {
                Text(
                    text = stringResource(R.string.ext_separate_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item(key = "manage-filters") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ExtensionFilter.entries.forEach { option ->
                        FilterChip(
                            selected = filter == option,
                            onClick = { filter = option },
                            label = { Text(option.label) },
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(key = "manage-empty") {
                    EmptyMessage(
                        if (filter == ExtensionFilter.AVAILABLE && query.isEmpty()) {
                            stringResource(R.string.ext_available_empty)
                        } else {
                            stringResource(R.string.ext_user_none)
                        }
                    )
                }
            } else {
                items(filtered, key = { it.manifest.id.value }) { ext ->
                    val extId = ext.manifest.id
                    val sensitiveCaps = ext.manifest.capabilities.filter { it.risk != RiskLevel.STANDARD }
                    val grants = extensionGrants[extId.value].orEmpty()
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            SegmentedListItem(
                                centerSlots = true,
                                leadingContent = { FeaturePlateIcon(IconRegistry.resolve(ext.manifest.icon)) },
                                headlineContent = { Text(ext.manifest.name) },
                                supportingContent = {
                                    val kind = if (ext.builtIn) "built-in" else "custom"
                                    val repoSuffix = ext.sourceRepo?.let { " · $it" }.orEmpty()
                                    Text("${extId.value} · v${ext.manifest.version} · $kind$repoSuffix")
                                },
                                trailingContent =
                                    if (ext.hidden) {
                                        {
                                            IconAction(
                                                icon = Icons.Filled.Add,
                                                contentDescription = stringResource(R.string.ext_add),
                                            ) {
                                                scope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        ExtensionHost.addBuiltIn(context, ext)
                                                    }
                                                    refresh++
                                                }
                                            }
                                        }
                                    } else {
                                        {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                IconAction(
                                                    icon =
                                                        if (ext.builtIn) {
                                                            Icons.Outlined.RemoveCircleOutline
                                                        } else {
                                                            Icons.Outlined.Delete
                                                        },
                                                    contentDescription =
                                                        stringResource(
                                                            if (ext.builtIn) {
                                                                R.string.ext_remove
                                                            } else {
                                                                R.string.stealth_uninstall
                                                            }
                                                        ),
                                                ) {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            ExtensionHost.removeExtension(context, ext)
                                                        }
                                                        refresh++
                                                    }
                                                }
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
                                        }
                                    },
                            )
                        }

                        val app = ext.manifest.app
                        if (app != null && !ext.hidden) {
                            item {
                                SegmentedListItem(
                                    centerSlots = true,
                                    leadingContent = {
                                        Icon(IconRegistry.resolve(app.icon), contentDescription = null)
                                    },
                                    headlineContent = { Text(app.name) },
                                    supportingContent = { Text(stringResource(R.string.ext_app_desc)) },
                                    switchState = extId in installedApps,
                                    onSwitchChange = { wanted ->
                                        scope.launch {
                                            val change =
                                                if (wanted) {
                                                    ExtensionApps.add(context, ext.manifest)
                                                } else {
                                                    ExtensionApps.remove(context, extId)
                                                }
                                            if (change is AppChange.Failed) {
                                                Toast.makeText(context, change.reason, Toast.LENGTH_LONG).show()
                                            }
                                            refresh++
                                        }
                                    },
                                )
                            }
                        }

                        if (!ext.hidden) {
                            sensitiveCaps.forEach { cap ->
                                item {
                                    val grant = grants[cap]
                                    val alwaysAllowed = grant is ExtensionGrant.Permanent
                                    val stateText =
                                        when (grant) {
                                            ExtensionGrant.Permanent ->
                                                stringResource(R.string.grant_dialog_button_allow_always)
                                            is ExtensionGrant.Timed -> stringResource(R.string.ext_perm_timed)
                                            ExtensionGrant.Once,
                                            ExtensionGrant.Denied,
                                            null -> stringResource(R.string.ext_perm_ask_every_time)
                                        }
                                    val (riskLabel, emphasis) =
                                        if (cap.risk == RiskLevel.HIGH) {
                                            stringResource(R.string.ext_risk_high) to ChipEmphasis.WARN
                                        } else {
                                            stringResource(R.string.ext_risk_elevated) to ChipEmphasis.SOFT
                                        }
                                    SegmentedListItem(
                                        centerSlots = true,
                                        leadingContent = {
                                            Icon(
                                                imageVector = Icons.Outlined.Shield,
                                                contentDescription = null,
                                                tint =
                                                    if (cap.risk == RiskLevel.HIGH) {
                                                        MaterialTheme.colorScheme.error
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                            )
                                        },
                                        headlineContent = {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(cap.shownLabel(), style = MaterialTheme.typography.bodyMedium)
                                                StatusChip(riskLabel, emphasis = emphasis)
                                            }
                                        },
                                        supportingContent = { Text(stateText) },
                                        switchState = alwaysAllowed,
                                        onSwitchChange = { allowAlways ->
                                            val perms = ExtensionHost.permissions(context)
                                            if (allowAlways) {
                                                perms.record(extId, cap, ExtensionGrant.Permanent)
                                            } else {
                                                perms.revoke(extId, cap)
                                            }
                                            refresh++
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    ExtensionUpdateDialogs(updates, onInstalled = { refresh++ })

    if (guideDialogOpen) {
        ExtensionGuideDialog(onDismiss = { guideDialogOpen = false })
    }
}

private const val EXT_DOCS_GUIDE_URL = "https://github.com/kasimeka/kirizuku/blob/extensions/docs/lua-extensions.md"
private const val EXT_DOCS_TYPES_URL = "https://github.com/kasimeka/kirizuku/blob/extensions/docs/lua-api/kiri.lua"
private const val EXT_DOCS_LIBRARY_URL = "https://github.com/kasimeka/kirizuku/blob/extensions/extensions/README.md"

@Composable
internal fun ExtensionGuideDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ext_guide_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ext_guide_body))
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    item {
                        SegmentedListItem(
                            centerSlots = true,
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.MenuBook,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ext_doc_guide)) },
                            supportingContent = { Text("docs/lua-extensions.md") },
                            onClick = { CustomTabsHelper.launchUrlOrCopy(context, EXT_DOCS_GUIDE_URL) },
                        )
                    }
                    item {
                        SegmentedListItem(
                            centerSlots = true,
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.MenuBook,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ext_doc_types)) },
                            supportingContent = { Text("docs/lua-api/kiri.lua") },
                            onClick = { CustomTabsHelper.launchUrlOrCopy(context, EXT_DOCS_TYPES_URL) },
                        )
                    }
                    item {
                        SegmentedListItem(
                            centerSlots = true,
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.MenuBook,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.ext_doc_library)) },
                            supportingContent = { Text("extensions/README.md") },
                            onClick = { CustomTabsHelper.launchUrlOrCopy(context, EXT_DOCS_LIBRARY_URL) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            PillButton(onClick = onDismiss) { Text(stringResource(R.string.done)) }
        },
    )
}

@Composable
internal fun CapabilityReviewDialog(
    manifest: ExtensionManifest,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConfirmDialog(
        title = stringResource(R.string.ext_capabilities_title),
        confirmLabel = stringResource(R.string.install),
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ext_capabilities_message, manifest.name, manifest.version))
            if (manifest.capabilities.isEmpty()) {
                Text(stringResource(R.string.ext_capabilities_none), style = MaterialTheme.typography.bodySmall)
            } else {
                manifest.capabilities.forEach { cap ->
                    val (riskLabel, emphasis) =
                        when (cap.risk) {
                            RiskLevel.HIGH -> stringResource(R.string.ext_risk_high) to ChipEmphasis.WARN
                            RiskLevel.ELEVATED -> stringResource(R.string.ext_risk_elevated) to ChipEmphasis.SOFT
                            RiskLevel.STANDARD -> stringResource(R.string.ext_risk_standard) to ChipEmphasis.NONE
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cap.shownLabel(), style = MaterialTheme.typography.bodyMedium)
                            Text(cap.shownSummary(), style = MaterialTheme.typography.bodySmall)
                        }
                        StatusChip(riskLabel, emphasis = emphasis)
                    }
                }
            }
        }
    }
}

internal fun queryDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
