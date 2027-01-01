package moe.shizuku.manager.ui.screen

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.ext.app.ExtensionAppPart
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.app.parts
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.cap.RiskLevel
import moe.shizuku.manager.ext.cap.shownLabel
import moe.shizuku.manager.ext.cap.shownSummary
import moe.shizuku.manager.ext.foreground.ForegroundService
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionChannel
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionTrack
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.ext.store.ListedFor
import moe.shizuku.manager.ext.store.shown
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.start.liveServerKind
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

private enum class ExtensionFilter(val label: String) {
    INSTALLED("Installed"),
    BUILT_IN("Built-in"),
    CUSTOM("Custom"),
    AVAILABLE("Available"),
}

/** Whether its name, id or description has [query] in it, whatever the case. */
internal fun InstalledExtension.matches(query: String): Boolean =
    listOf(manifest.name, manifest.id.value, manifest.description).any { it.contains(query.trim(), ignoreCase = true) }

/** Full-screen Material 3 Expressive manager for built-in, optional, and custom Lua extensions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManageExtensionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var refresh by remember { mutableIntStateOf(0) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ExtensionFilter.INSTALLED) }
    var allExtensions by remember { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var extensionGrants by remember { mutableStateOf<Map<String, Map<Capability, ExtensionGrant>>>(emptyMap()) }
    // Null while root is not in use: then there is nothing to show about it.
    var rootGrants by remember { mutableStateOf<Map<ExtensionId, Set<Capability>>?>(null) }
    var appParts by remember { mutableStateOf<Map<ExtensionId, Set<ExtensionAppPart>>>(emptyMap()) }
    var adding by remember { mutableStateOf<InstalledExtension?>(null) }
    var guideDialogOpen by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf<ExtensionId?>(null) }
    var checkingUpdates by remember { mutableStateOf(false) }
    val updates = remember { ExtensionUpdatesState() }
    val appChanges = remember { Mutex() }
    var appChangesUnderWay by remember { mutableIntStateOf(0) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) { rootGrants = withContext(Dispatchers.IO) { readRootGrants(context) } }
    LaunchedEffect(refresh) {
        val (loaded, grants, parts) =
            withContext(Dispatchers.IO) {
                val items = ExtensionHost.store(context).listEffective()
                val perms = ExtensionHost.permissions(context)
                Triple(
                    items,
                    items.associate { ext ->
                        ext.manifest.id.value to perms.listGrants(ext.manifest.id, PermissionLevel.ADB)
                    },
                    items.associate { it.manifest.id to ExtensionApps.parts(context, it.manifest) },
                )
            }
        allExtensions = loaded
        extensionGrants = grants
        // Those that were tapped meanwhile are not installed yet, and would be switched back.
        if (appChangesUnderWay == 0) appParts = parts
    }

    val query = searchQuery.trim()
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
                matchesFilter && ext.matches(query)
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
                        icon = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.ext_check_updates),
                        enabled = !checkingUpdates,
                    ) {
                        checkingUpdates = true
                        scope.launch {
                            updates.check(context, allExtensions)
                            checkingUpdates = false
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
                    val grants = extensionGrants[extId.value].orEmpty()
                    // The switches of its app are the consent that [Capability.APP] would ask for.
                    val sensitiveCaps =
                        ext.manifest.capabilities.filter {
                            it.risk != RiskLevel.STANDARD && (it != Capability.APP || it in grants)
                        }
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            SegmentedListItem(
                                centerSlots = true,
                                leadingContent = { FeaturePlateIcon(IconRegistry.resolve(ext.manifest.icon)) },
                                headlineContent = { Text(ext.manifest.name) },
                                supportingContent = {
                                    val kind = if (ext.builtIn) "built-in" else "custom"
                                    val repoSuffix = ext.manifest.repo?.let { " · $it" }.orEmpty()
                                    val head =
                                        (ext.track as? ExtensionTrack.Head)?.let { " · HEAD ${it.shown}" }.orEmpty()
                                    Text("${extId.value} · v${ext.manifest.version}$head · $kind$repoSuffix")
                                },
                                trailingContent =
                                    if (ext.hidden) {
                                        {
                                            IconAction(
                                                icon = Icons.Filled.Add,
                                                contentDescription = stringResource(R.string.ext_add),
                                            ) {
                                                if (ext.manifest.app != null) {
                                                    adding = ext
                                                } else {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            ExtensionHost.addBuiltIn(context, ext)
                                                        }
                                                        refresh++
                                                    }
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
                                                                R.string.uninstall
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

                        if (ext.manifest.repo != null && !ext.hidden) {
                            item {
                                val detail =
                                    if (switching == extId) R.string.ext_discover_downloading
                                    else R.string.ext_channel_switch_desc
                                SegmentedListItem(
                                    centerSlots = true,
                                    switchEnabled = switching == null,
                                    leadingContent = { Icon(Icons.Outlined.Code, contentDescription = null) },
                                    headlineContent = { Text(stringResource(R.string.ext_channel_head)) },
                                    supportingContent = { Text(stringResource(detail)) },
                                    switchState = ext.track is ExtensionTrack.Head,
                                    onSwitchChange = { wanted ->
                                        switching = extId
                                        scope.launch {
                                            val channel =
                                                if (wanted) ExtensionChannel.HEAD else ExtensionChannel.RELEASES
                                            switchChannel(context, ext, channel, updates)
                                            switching = null
                                            refresh++
                                        }
                                    },
                                )
                            }
                        }

                        val app = ext.manifest.app
                        if (app != null && !ext.hidden) {
                            val chosen = appParts[extId].orEmpty()
                            app.parts.forEach { part ->
                                item {
                                    ExtensionAppPartRow(app, part, checked = part in chosen) { wanted ->
                                        val before = appParts[extId].orEmpty()
                                        val parts = if (wanted) before + part else before - part
                                        appParts = appParts + (extId to parts)
                                        appChangesUnderWay++
                                        scope.launch {
                                            try {
                                                // One after another, each with what is chosen by then.
                                                appChanges.withLock {
                                                    chooseExtensionApp(context, ext.manifest, appParts[extId].orEmpty())
                                                }
                                            } finally {
                                                appChangesUnderWay--
                                            }
                                            refresh++
                                        }
                                    }
                                }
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
                                                perms.record(extId, cap, ExtensionGrant.Permanent, PermissionLevel.ADB)
                                            } else {
                                                perms.revoke(extId, cap, PermissionLevel.ADB)
                                            }
                                            if (ext.manifest.hooks.onAppChanged) ForegroundService.refresh(context)
                                            refresh++
                                        },
                                    )
                                }
                                val asRoot = cap in rootGrants?.get(extId).orEmpty()
                                if (rootGrants != null && (asRoot || grants[cap] is ExtensionGrant.Permanent)) {
                                    item {
                                        AsRootRow(asRoot) { allowed ->
                                            val grant = if (allowed) ExtensionGrant.Permanent else ExtensionGrant.Denied
                                            scope.launch {
                                                if (allowed && !mayAllowRoot(context)) return@launch
                                                ExtensionHost.permissions(context)
                                                    .record(extId, cap, grant, PermissionLevel.ROOT)
                                                refresh++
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

    ExtensionUpdateDialogs(updates, onInstalled = { refresh++ })

    adding?.let { ext ->
        fun add(parts: Set<ExtensionAppPart>) {
            adding = null
            scope.launch {
                withContext(Dispatchers.IO) { ExtensionHost.addBuiltIn(context, ext) }
                chooseExtensionApp(context, ext.manifest, parts)
                refresh++
            }
        }
        ExtensionAppDialog(
            manifests = listOf(ext.manifest),
            onDismiss = { add(emptySet()) },
            onConfirm = { chosen -> add(chosen.getValue(ext.manifest.id)) },
        )
    }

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
    onConfirm: (Set<ExtensionAppPart>) -> Unit,
) {
    val context = LocalContext.current
    val app = manifest.app
    val capabilities = manifest.capabilities - Capability.APP
    var parts by remember(manifest) { mutableStateOf(ExtensionApps.parts(context, manifest)) }
    ConfirmDialog(
        title = stringResource(R.string.ext_capabilities_title),
        confirmLabel = stringResource(R.string.install),
        onDismiss = onDismiss,
        onConfirm = { onConfirm(parts) },
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.ext_capabilities_message, manifest.name, manifest.version))
            if (capabilities.isEmpty()) {
                Text(stringResource(R.string.ext_capabilities_none), style = MaterialTheme.typography.bodySmall)
            } else {
                capabilities.forEach { cap ->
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
                    ListedFor(cap, manifest)
                }
            }
            if (app != null) {
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    app.parts.forEach { part ->
                        item {
                            ExtensionAppPartRow(app, part, checked = part in parts) { wanted ->
                                parts = if (wanted) parts + part else parts - part
                            }
                        }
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

/** Blocking. What each extension may do as root for good; null while root is not in use. */
private fun readRootGrants(context: Context): Map<ExtensionId, Set<Capability>>? {
    val permissions = ExtensionHost.permissions(context)
    val grants =
        ExtensionHost.store(context).listEffective().associate { extension ->
            val id = extension.manifest.id
            id to permissions.listGrants(id, PermissionLevel.ROOT).filterValues { it == ExtensionGrant.Permanent }.keys
        }
    val usesRoot = liveServerKind() == ROOT || ShizukuSettings.getRootWorked() || grants.values.any { it.isNotEmpty() }
    return grants.takeIf { usesRoot }
}

private suspend fun mayAllowRoot(context: Context): Boolean =
    (context as? ComponentActivity)?.let { GrantAuthenticator.authenticate(it) } == true

@Composable
private fun AsRootRow(allowed: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        centerSlots = true,
        headlineContent = {
            Text(stringResource(R.string.level_root), style = MaterialTheme.typography.bodyMedium)
        },
        supportingContent = { Text(stringResource(R.string.level_root_summary)) },
        switchState = allowed,
        onSwitchChange = onChange,
    )
}
