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
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.ui.graphics.Color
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
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ext.store.InstallResult
import moe.shizuku.manager.ui.Destination
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.televisionReturnFocus

private val ActiveDotSize = 10.dp

/** Not a theme role: the palette follows the wallpaper, and this dot must mean the same on every device. */
private val ActiveGreen = Color(0xFF34C759)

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
    var activeKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var luaItems by remember { mutableStateOf<List<ExtensionToolboxItem>>(emptyList()) }
    var pendingInstall by remember { mutableStateOf<PendingExtensionInstall?>(null) }

    val installPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val (fileName, bytes) =
                    withContext(Dispatchers.IO) {
                        val name = queryDisplayName(context, uri) ?: "extension.zip"
                        val data =
                            context.contentResolver.openInputStream(uri)?.use {
                                ExtensionStore.readBounded(it, ExtensionStore.MAX_ARCHIVE_BYTES)
                            }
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
                when (
                    val inspected =
                        withContext(Dispatchers.IO) { ExtensionHost.store(context).inspectPackage(bytes, fileName) }
                ) {
                    is ManifestResult.Ok ->
                        pendingInstall = PendingExtensionInstall(fileName, bytes, inspected.manifest)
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
        activeKeys = activeSet
    }

    val rows = luaItems.map { it to it.title }.sortedBy { (_, label) -> label.lowercase() }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            title = BarTitle.Text(stringResource(R.string.tab_toolbox)),
            actions = {
                IconAction(
                    icon = Icons.Outlined.Storefront,
                    contentDescription = stringResource(R.string.ext_discover_title),
                ) { onDiscoverExtensions() }
                IconAction(
                    icon = Icons.Outlined.Tune,
                    contentDescription = stringResource(R.string.ext_manage),
                ) { onManageExtensions() }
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

            items(rows, key = { (item, _) -> item.route }) { (item, label) ->
                val ext = item.extension
                SegmentedCard {
                    SegmentedListItem(
                        modifier = Modifier.televisionReturnFocus(Destination.Extension(item)),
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
                                                .background(ActiveGreen, CircleShape)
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
                        switchState = ext.enabled,
                        onSwitchChange = { enabled ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ExtensionHost.setExtensionEnabled(context, ext, enabled)
                                }
                                refresh++
                            }
                        },
                        trailingContent = null,
                        onClick = {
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
                        },
                    )
                }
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
                    when (
                        val result =
                            withContext(Dispatchers.IO) {
                                ExtensionHost.store(context).installPackage(pending.bytes, pending.fileName)
                            }
                    ) {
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
}
