package moe.shizuku.manager.ui.screen

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.disableOverlayProtection
import moe.shizuku.manager.authorization.enableOverlayProtection
import moe.shizuku.manager.authorization.findActivity
import moe.shizuku.manager.control.AllowedAutomationCaller
import moe.shizuku.manager.control.ControlMethod
import moe.shizuku.manager.control.ControlProvider
import moe.shizuku.manager.control.MAX_ALLOWED_CALLERS
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import rikka.core.util.ClipboardUtils

/** The runtime package: a hidden copy answers to its own name, not the build-time one. */
private val PACKAGE: String
    get() = ShizukuApplication.appContext.packageName

private const val SIGNER_PREVIEW_LEN = 12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntentsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ShizukuSettings.getAutomationEnabled()) }
    var allowlist by remember { mutableStateOf(ShizukuSettings.getAutomationAllowlist()) }
    var pickingApp by remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val activityWindow = context.findActivity()?.window
        activityWindow?.enableOverlayProtection()
        onDispose { activityWindow?.disableOverlayProtection() }
    }

    fun copy(label: String, text: String) {
        if (ClipboardUtils.put(context, text)) {
            Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        }
    }

    fun updateAllowlist(next: List<AllowedAutomationCaller>) {
        allowlist = next
        ShizukuSettings.setAutomationAllowlist(next)
    }

    val authority = "$PACKAGE.control"

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(BarTitle.Text(stringResource(R.string.intents_title)), navigation = BarNavigation.Back(onBack))

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.intents_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_automation_enable)) },
                                supportingContent = {
                                    Text(stringResource(R.string.intents_automation_enable_summary))
                                },
                                switchState = enabled,
                                onSwitchChange = { checked ->
                                    enabled = checked
                                    ShizukuSettings.setAutomationEnabled(checked)
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_allowed_apps)) },
                                supportingContent = {
                                    Text(
                                        if (allowlist.isEmpty()) stringResource(R.string.intents_allowed_apps_empty)
                                        else "${allowlist.size} / $MAX_ALLOWED_CALLERS"
                                    )
                                },
                                trailingContent = {
                                    PillButtonQuiet(
                                        enabled = allowlist.size < MAX_ALLOWED_CALLERS,
                                        onClick = { pickingApp = true },
                                    ) {
                                        Text(stringResource(R.string.intents_add_app))
                                    }
                                },
                            )
                        }
                        allowlist.forEach { caller ->
                            item {
                                SegmentedListItem(
                                    headlineContent = { Text(caller.packageName) },
                                    supportingContent = {
                                        Text(
                                            "SHA-256: ${caller.signer.hex.take(SIGNER_PREVIEW_LEN)}…",
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    },
                                    trailingContent = {
                                        PillButtonQuiet(
                                            onClick = {
                                                updateAllowlist(
                                                    allowlist.filterNot { it.packageName == caller.packageName }
                                                )
                                            }
                                        ) {
                                            Text(stringResource(R.string.intents_remove_app))
                                        }
                                    },
                                )
                            }
                        }
                        // The one broadcast this app sends: an automation matches it to react to Shizuku stopping.
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_status_broadcast)) },
                                supportingContent = {
                                    Column {
                                        Text("$PACKAGE.SHIZUKU_CHANGED", fontFamily = FontFamily.Monospace)
                                        Text(stringResource(R.string.intents_status_broadcast_extra))
                                    }
                                },
                                trailingContent = {
                                    PillButtonQuiet(onClick = { copy("Copied", "$PACKAGE.SHIZUKU_CHANGED") }) {
                                        Text(stringResource(R.string.copy))
                                    }
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_adb_command)) },
                                supportingContent = {
                                    Column {
                                        Text(Starter.adbCommand, fontFamily = FontFamily.Monospace)
                                        Text(stringResource(R.string.intents_adb_command_linked))
                                        Text(Starter.linkedAdbCommand, fontFamily = FontFamily.Monospace)
                                    }
                                },
                                trailingContent = {
                                    PillButtonQuiet(onClick = { copy("Copied", Starter.adbCommand) }) {
                                        Text(stringResource(R.string.copy))
                                    }
                                },
                            )
                        }
                    }
                }

                item {
                    Text(
                        text = stringResource(R.string.intents_values),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }

                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            CopyRow(
                                label = stringResource(R.string.intents_provider_authority),
                                value = authority,
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        methods.forEach { (label, method) ->
                            item {
                                CopyRow(
                                    label = stringResource(label),
                                    value = contentCall(authority, method),
                                    onCopy = { copy("Copied", it) },
                                )
                            }
                        }
                    }
                }
            }

            ScrollToTopButton(
                listState = listState,
                bottomPadding = 16.dp,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }

    if (pickingApp) {
        AutomationAppPickerDialog(
            alreadyAllowed = allowlist.mapTo(HashSet()) { it.packageName },
            onDismiss = { pickingApp = false },
            onPick = { pkg ->
                pickingApp = false
                val sha = ControlProvider.resolvePackageSigner(context, pkg)
                if (sha != null && allowlist.none { it.packageName == pkg }) {
                    updateAllowlist(allowlist + AllowedAutomationCaller(pkg, sha))
                }
            },
        )
    }
}

@Composable
private fun AutomationAppPickerDialog(
    alreadyAllowed: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val context = LocalContext.current
    val pm = context.packageManager
    var query by remember { mutableStateOf("") }
    val installed by
        produceState(emptyList<Pair<String, String>>(), alreadyAllowed) {
            value =
                withContext(Dispatchers.IO) {
                    // Only apps this app can see: ControlProvider pins a caller's signer through this same package
                    // manager.
                    @SuppressLint("QueryPermissionsNeeded")
                    val apps =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
                        } else {
                            @Suppress("DEPRECATION") pm.getInstalledApplications(0)
                        }
                    apps
                        .asSequence()
                        .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                        .filter { it.packageName != context.packageName && it.packageName !in alreadyAllowed }
                        .map { app ->
                            val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(app.packageName)
                            label to app.packageName
                        }
                        .sortedBy { it.first.lowercase() }
                        .toList()
                }
        }
    val filtered =
        remember(installed, query) {
            if (query.isBlank()) installed
            else
                installed.filter { (label, pkg) ->
                    label.contains(query, ignoreCase = true) || pkg.contains(query, ignoreCase = true)
                }
        }

    CancelDialog(title = stringResource(R.string.intents_add_app), onDismiss = onDismiss) {
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            (dialogView.parent as? DialogWindowProvider)?.window?.enableOverlayProtection()
            onDispose {}
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.search_apps)) },
                modifier = Modifier.fillMaxWidth(),
            )
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(filtered, key = { it.second }) { (label, pkg) ->
                    ListItem(
                        modifier = Modifier.clickable { onPick(pkg) },
                        content = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(pkg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String, onCopy: (String) -> Unit) {
    SegmentedListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(value, fontFamily = FontFamily.Monospace) },
        trailingContent = {
            PillButtonQuiet(onClick = { onCopy(value) }) {
                Text(stringResource(R.string.copy))
            }
        },
    )
}

private val methods =
    listOf(
        R.string.start to ControlMethod.START.wire,
        R.string.stop to ControlMethod.STOP.wire,
        R.string.intents_watchdog_on to ControlMethod.WATCHDOG_ENABLE.wire,
        R.string.intents_watchdog_off to ControlMethod.WATCHDOG_DISABLE.wire,
        R.string.intents_watchdog_toggle to ControlMethod.WATCHDOG_TOGGLE.wire,
        R.string.intents_watchdog_status to ControlMethod.WATCHDOG_STATUS.wire,
    )

private fun contentCall(authority: String, method: String): String =
    "adb shell content call --uri content://$authority --method $method"
