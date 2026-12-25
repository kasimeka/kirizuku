package moe.shizuku.manager.ui.screen

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.RiskLevel
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ext.store.InstallResult
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.toolbox.ToolboxSlice
import moe.shizuku.manager.toolbox.ToolboxSlices
import moe.shizuku.manager.ui.Destination
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveCard
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.televisionReturnFocus

private val ActiveDotSize = 10.dp

/** Not a theme role: the palette follows the wallpaper, and this dot must mean the same on every device. */
private val ActiveGreen = Color(0xFF34C759)

private sealed interface ToolboxRow {
    val key: String
    val icon: ImageVector
    val destination: Destination

    data class KotlinTool(val slice: ToolboxSlice, val titleRes: Int) : ToolboxRow {
        override val key: String = "kt:${slice.route}"
        override val icon: ImageVector = slice.icon
        override val destination: Destination = Destination.Tool(slice)
    }

    data class LuaExtension(val item: ExtensionToolboxItem) : ToolboxRow {
        override val key: String = item.route
        override val icon: ImageVector = item.icon
        override val destination: Destination = Destination.Extension(item)
    }
}

private data class PendingInstall(
    val fileName: String,
    val bytes: ByteArray,
    val manifest: ExtensionManifest,
)

/** Unified Toolbox & Lua Extensions launcher and manager. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolboxScreen(
    bottomPadding: Dp,
    active: Boolean = true,
    onOpenTool: (ToolboxSlice) -> Unit,
    onOpenExtension: (ExtensionToolboxItem) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var refresh by remember { mutableIntStateOf(0) }
    var activeKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var supportedKotlin by remember { mutableStateOf(ToolboxSlices.ALL.filter { it.isSupported() }) }
    var luaItems by remember { mutableStateOf<List<ExtensionToolboxItem>>(emptyList()) }
    var userExtensions by remember { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var allExtensions by remember { mutableStateOf<List<InstalledExtension>>(emptyList()) }
    var extensionGrants by remember { mutableStateOf<Map<String, Map<Capability, ExtensionGrant>>>(emptyMap()) }
    var pendingInstall by remember { mutableStateOf<PendingInstall?>(null) }
    var manageSheetOpen by remember { mutableStateOf(false) }
    var guideDialogOpen by remember { mutableStateOf(false) }

    val installPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val (fileName, bytes) =
                    withContext(Dispatchers.IO) {
                        val name = queryDisplayName(context, uri) ?: "extension.kiriext"
                        val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        name to data
                    }
                if (bytes == null) {
                    Toast.makeText(
                        context,
                        resources.getString(R.string.ext_install_failed, "unreadable file"),
                        Toast.LENGTH_LONG,
                    ).show()
                    return@launch
                }
                when (val inspected = withContext(Dispatchers.IO) { ExtensionHost.store(context).inspectPackage(bytes, fileName) }) {
                    is ManifestResult.Ok -> pendingInstall = PendingInstall(fileName, bytes, inspected.manifest)
                    is ManifestResult.Err ->
                        Toast.makeText(
                            context,
                            resources.getString(R.string.ext_install_failed, inspected.reason),
                            Toast.LENGTH_LONG,
                        ).show()
                }
            }
        }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (active) refresh++
    }
    LaunchedEffect(active, refresh) {
        if (!active) return@LaunchedEffect
        val loadedKotlin = withContext(Dispatchers.IO) { ToolboxSlices.ALL.filter { it.askSupported() } }
        val loadedLua =
            withContext(Dispatchers.IO) {
                ExtensionHost.listAllToolboxItems(context).filter { it.isSupported() }
            }
        val loadedUser = withContext(Dispatchers.IO) { ExtensionHost.store(context).listUser() }
        val loadedAll = loadedLua.map { it.extension }
        val grants =
            withContext(Dispatchers.IO) {
                val perms = ExtensionHost.permissions(context)
                loadedAll.associate { ext ->
                    ext.manifest.id.value to perms.listGrants(ext.manifest.id)
                }
            }
        val activeSet =
            withContext(Dispatchers.IO) {
                buildSet {
                    loadedKotlin.forEach { if (it.isActive(context)) add("kt:${it.route}") }
                    loadedLua.forEach { if (it.extension.enabled && it.isActive()) add(it.route) }
                }
            }
        supportedKotlin = loadedKotlin
        luaItems = loadedLua
        userExtensions = loadedUser
        allExtensions = loadedAll
        extensionGrants = grants
        activeKeys = activeSet
    }

    val rows =
        (supportedKotlin.map { ToolboxRow.KotlinTool(it, it.title) to stringResource(it.title) } +
                luaItems.map { ToolboxRow.LuaExtension(it) to it.title })
            .sortedBy { (_, label) -> label.lowercase() }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title = BarTitle.Text(stringResource(R.string.tab_toolbox)),
            actions = {
                IconAction(
                    icon = Icons.Outlined.Tune,
                    contentDescription = stringResource(R.string.ext_manage),
                ) { manageSheetOpen = true }
                IconAction(
                    icon = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.ext_install),
                ) { installPicker.launch(arrayOf("*/*")) }
            },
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
            item(key = "lua-modules-header") {
                Text(
                    text = stringResource(R.string.ext_modules_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            items(rows, key = { (row, _) -> row.key }) { (row, label) ->
                val isEnabled = row !is ToolboxRow.LuaExtension || row.item.extension.enabled
                SegmentedCard {
                    SegmentedListItem(
                        modifier = Modifier.televisionReturnFocus(row.destination),
                        centerSlots = true,
                        leadingContent = {
                            Box {
                                FeaturePlateIcon(row.icon)
                                if (isEnabled && row.key in activeKeys) {
                                    Box(
                                        modifier =
                                            Modifier.align(Alignment.BottomEnd)
                                                .offset(x = 2.dp, y = 2.dp)
                                                .size(ActiveDotSize)
                                                .background(ActiveGreen, CircleShape)
                                    )
                                }
                            }
                        },
                        headlineContent = { Text(label) },
                        supportingContent =
                            when {
                                row is ToolboxRow.LuaExtension && !row.item.extension.enabled -> {
                                    { Text(stringResource(R.string.ext_module_unloaded)) }
                                }
                                row is ToolboxRow.LuaExtension && !row.item.extension.manifest.hasUi -> {
                                    { Text(stringResource(R.string.ext_module_background)) }
                                }
                                row is ToolboxRow.LuaExtension -> {
                                    { Text(stringResource(R.string.ext_module_badge)) }
                                }
                                else -> null
                            },
                        switchState = if (row is ToolboxRow.LuaExtension) row.item.extension.enabled else null,
                        onSwitchChange =
                            if (row is ToolboxRow.LuaExtension) {
                                { enabled ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            ExtensionHost.setExtensionEnabled(context, row.item.extension, enabled)
                                        }
                                        refresh++
                                    }
                                }
                            } else {
                                null
                            },
                        trailingContent =
                            if (row is ToolboxRow.KotlinTool) {
                                {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                    )
                                }
                            } else {
                                null
                            },
                        onClick = {
                            when (row) {
                                is ToolboxRow.KotlinTool -> onOpenTool(row.slice)
                                is ToolboxRow.LuaExtension -> {
                                    if (!row.item.extension.enabled) {
                                        Toast.makeText(
                                                context,
                                                resources.getString(R.string.ext_module_disabled_toast),
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                    } else if (!row.item.extension.manifest.hasUi) {
                                        Toast.makeText(
                                                context,
                                                resources.getString(R.string.ext_module_background_toast),
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                    } else {
                                        onOpenExtension(row.item)
                                    }
                                }
                            }
                        },
                    )
                }
            }

            item(key = "lua-extensions-callout") {
                ExpressiveCard(
                    icon = Icons.Outlined.Widgets,
                    title = stringResource(R.string.ext_guide_title),
                    body = stringResource(R.string.ext_guide_summary),
                    onClick = { guideDialogOpen = true },
                    trailing = {
                        PillButtonQuiet(onClick = { guideDialogOpen = true }) {
                            Text(stringResource(R.string.ext_guide_button))
                        }
                    },
                )
            }
        }
    }

    pendingInstall?.let { pending ->
        CapabilityReviewDialog(
            manifest = pending.manifest,
            onDismiss = { pendingInstall = null },
            onConfirm = {
                pendingInstall = null
                scope.launch {
                    when (val result = withContext(Dispatchers.IO) { ExtensionHost.store(context).installPackage(pending.bytes, pending.fileName) }) {
                        is InstallResult.Ok -> {
                            Toast.makeText(
                                context,
                                resources.getString(R.string.ext_installed, result.manifest.name),
                                Toast.LENGTH_SHORT,
                            ).show()
                            refresh++
                        }
                        is InstallResult.Err ->
                            Toast.makeText(
                                context,
                                resources.getString(R.string.ext_install_failed, result.reason),
                                Toast.LENGTH_LONG,
                            ).show()
                    }
                }
            },
        )
    }

    if (manageSheetOpen) {
        ModalBottomSheet(onDismissRequest = { manageSheetOpen = false }) {
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.ext_manage), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.ext_modules_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                allExtensions.forEach { ext ->
                    val extId = ext.manifest.id
                    val sensitiveCaps = ext.manifest.capabilities.filter { it.risk != RiskLevel.STANDARD }
                    val grants = extensionGrants[extId.value].orEmpty()
                    SegmentedCard {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SegmentedListItem(
                                headlineContent = { Text(ext.manifest.name) },
                                supportingContent = {
                                    val kind = if (ext.builtIn) "built-in" else "custom"
                                    Text("${extId.value} · v${ext.manifest.version} · $kind")
                                },
                                switchState = ext.enabled,
                                onSwitchChange = { enabled ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            ExtensionHost.setExtensionEnabled(context, ext, enabled)
                                        }
                                        refresh++
                                    }
                                },
                                trailingContent =
                                    if (!ext.builtIn) {
                                        {
                                            IconAction(
                                                Icons.Outlined.Delete,
                                                contentDescription = stringResource(R.string.stealth_uninstall),
                                            ) {
                                                ExtensionHost.store(context).uninstall(extId)
                                                refresh++
                                            }
                                        }
                                    } else {
                                        null
                                    },
                            )
                            if (sensitiveCaps.isEmpty()) {
                                Text(
                                    stringResource(R.string.ext_perm_none_sensitive),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                )
                            } else {
                                sensitiveCaps.forEach { cap ->
                                    val grant = grants[cap]
                                    val alwaysAllowed = grant is ExtensionGrant.Permanent
                                    val stateText =
                                        when (grant) {
                                            ExtensionGrant.Permanent ->
                                                stringResource(R.string.grant_dialog_button_allow_always)
                                            is ExtensionGrant.Timed ->
                                                stringResource(R.string.ext_perm_timed)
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
                                        headlineContent = {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(cap.label, style = MaterialTheme.typography.bodyMedium)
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
                if (userExtensions.isEmpty()) {
                    EmptyMessage(stringResource(R.string.ext_user_none))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButtonQuiet(
                        onClick = {
                            manageSheetOpen = false
                            guideDialogOpen = true
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.ext_guide_button)) }
                    PillButton(
                        onClick = {
                            manageSheetOpen = false
                            installPicker.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.ext_install)) }
                }
            }
        }
    }

    if (guideDialogOpen) {
        AppAlertDialog(
            onDismissRequest = { guideDialogOpen = false },
            title = { Text(stringResource(R.string.ext_guide_title)) },
            text = { Text(stringResource(R.string.ext_guide_body)) },
            confirmButton = {
                PillButton(onClick = { guideDialogOpen = false }) { Text(stringResource(R.string.done)) }
            },
        )
    }
}

@Composable
private fun CapabilityReviewDialog(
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
                            Text(cap.label, style = MaterialTheme.typography.bodyMedium)
                            Text(cap.summary, style = MaterialTheme.typography.bodySmall)
                        }
                        StatusChip(riskLabel, emphasis = emphasis)
                    }
                }
            }
        }
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
