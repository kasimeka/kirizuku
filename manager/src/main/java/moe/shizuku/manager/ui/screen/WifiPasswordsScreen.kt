package moe.shizuku.manager.ui.screen

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.WifiBackup
import moe.shizuku.manager.manage.WifiCli
import moe.shizuku.manager.manage.WifiControl
import moe.shizuku.manager.manage.WifiPasswords
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SearchField
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.Diag

/** The key comes from the privileged read and the id from `cmd wifi`; neither has both, so they join on the name. */
private data class WifiRow(
    val ssid: String,
    val password: String,
    val security: String,
    /** Null when the shell's list does not have this name, so nothing can be done to it. */
    val id: Int?,
)

/**
 * Saved networks' keys (see [WifiPasswords]) and connect/forget through `cmd wifi` (see [WifiControl]). Keys are
 * revealed a row at a time, since a screen full of them is one somebody photographs.
 */
@Composable
fun WifiPasswordsScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var outcome by remember { mutableStateOf<WifiPasswords.Outcome?>(null) }
    var connected by remember { mutableStateOf<String?>(null) }
    // Null while unknown, which is not off.
    var radioOn by remember { mutableStateOf<Boolean?>(null) }
    var ids by remember { mutableStateOf(emptyMap<String, Int>()) }
    // By SSID, not index: a re-read can reorder the list.
    var revealed by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<WifiDialog?>(null) }
    var busy by remember { mutableStateOf(false) }
    var readable by remember { mutableStateOf(emptyList<WifiPasswords.SavedNetwork>()) }
    var exportRows by remember { mutableStateOf(emptyList<WifiBackup.Network>()) }
    var exportFormat by remember { mutableStateOf(WifiBackup.Format.COMPRESSED) }
    var exportPassword by remember { mutableStateOf("") }
    var importPassword by remember { mutableStateOf("") }

    // Read together, so the list never re-sorts itself when the connected name arrives.
    LaunchedEffect(version) {
        outcome = null
        val read =
            withContext(Dispatchers.IO) {
                Triple(WifiPasswords.read(), WifiControl.state(), WifiControl.saved())
            }
        val networks = (read.first as? WifiPasswords.Outcome.Networks)?.items.orEmpty()
        outcome = read.first
        readable = networks
        connected = read.second?.connected
        radioOn = read.second?.enabled

        ids = WifiCli.idsBySsid(read.third.orEmpty(), networks.size, ids)
    }

    fun perform(action: suspend () -> String) {
        scope.launch {
            busy = true
            val message = withContext(Dispatchers.IO) { action() }
            busy = false
            toast(context, message)
            version++
        }
    }

    fun importFailed(log: String) {
        Diag.warn(TAG, log)
        toast(context, resources.getString(R.string.wifi_backup_unreadable))
    }

    fun importNetworks(networks: List<WifiBackup.Network>) {
        perform {
            val added = WifiControl.importAll(networks)
            resources.getQuantityString(R.plurals.wifi_backup_imported, networks.size, added, networks.size)
        }
    }

    val createFile =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(EXPORT_MIME)) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            perform { exportMessage(context, uri, exportRows, exportFormat, exportPassword) }
        }

    val openFile =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                busy = true
                val bytes = withContext(Dispatchers.IO) { readFile(context, uri) }
                busy = false
                if (bytes == null) {
                    toast(context, resources.getString(R.string.wifi_backup_unreadable))
                    return@launch
                }

                val decoded = withContext(Dispatchers.IO) { WifiBackup.decode(bytes, password = null) }
                when (decoded) {
                    is WifiBackup.Decoded.Networks -> importNetworks(decoded.networks)
                    WifiBackup.Decoded.NeedsPassword -> {
                        importPassword = ""
                        dialog = WifiDialog.ImportPassword(bytes)
                    }

                    WifiBackup.Decoded.Failed ->
                        importFailed("import failed: ${bytes.size} bytes, ${WifiBackup.kind(bytes)}")
                }
            }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        WifiTopBar(
            busy = busy,
            onBack = onBack,
            onRefresh = { version++ },
            onExport = {
                exportRows = readable.map { WifiBackup.Network(it.ssid, it.password, it.security) }
                exportPassword = ""
                dialog = WifiDialog.Export
            },
            // Any type: some phones classify a .json as nothing in particular.
            onImport = { openFile.launch(arrayOf("*/*")) },
            onForgetAll = { dialog = WifiDialog.ForgetAll },
        )

        when (val current = outcome) {
            null -> LoadingMessage()
            is WifiPasswords.Outcome.NoServer -> EmptyMessage(stringResource(R.string.wifi_passwords_needs_shizuku))
            is WifiPasswords.Outcome.Failed -> EmptyMessage(stringResource(R.string.wifi_passwords_failed))
            is WifiPasswords.Outcome.Networks ->
                NetworkList(
                    items = current.items,
                    query = query,
                    onQuery = { query = it },
                    connected = connected,
                    radioOff = radioOn == false,
                    ids = ids,
                    revealed = revealed,
                    onToggleReveal = { ssid ->
                        revealed = toggled(revealed, ssid)
                    },
                    busy = busy,
                    menuFor = menuFor,
                    onMenuFor = { menuFor = it },
                    onConnect = { network ->
                        perform {
                            connectMessage(
                                resources,
                                network,
                                WifiControl.connect(network.ssid, network.security, network.password),
                            )
                        }
                    },
                    onForget = { dialog = WifiDialog.Forget(it) },
                    bottomPadding = bottomPadding,
                )
        }
    }

    when (val open = dialog) {
        null -> Unit
        is WifiDialog.Forget ->
            ConfirmDialog(
                title = stringResource(R.string.wifi_passwords_forget),
                message = stringResource(R.string.wifi_passwords_forget_message, open.network.ssid),
                onDismiss = { dialog = null },
                onConfirm = {
                    dialog = null
                    val id = open.network.id ?: return@ConfirmDialog
                    perform { forgetMessage(resources, open.network.ssid, WifiControl.forget(id)) }
                },
            )

        WifiDialog.ForgetAll ->
            ConfirmDialog(
                title = stringResource(R.string.wifi_passwords_forget_all),
                message = stringResource(R.string.wifi_passwords_forget_all_message),
                onDismiss = { dialog = null },
                onConfirm = {
                    dialog = null
                    perform {
                        val gone = WifiControl.forgetAll()
                        resources.getQuantityString(R.plurals.wifi_passwords_forgot_all, gone, gone)
                    }
                },
            )

        WifiDialog.Export ->
            ExportDialog(
                format = exportFormat,
                onFormat = { exportFormat = it },
                password = exportPassword,
                onPassword = { exportPassword = it },
                onDismiss = { dialog = null },
                onConfirm = {
                    dialog = null
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    createFile.launch(WifiBackup.fileName(exportFormat, exportPassword.isNotEmpty(), stamp))
                },
            )

        is WifiDialog.ImportPassword ->
            ImportPasswordDialog(
                password = importPassword,
                onPassword = { importPassword = it },
                onDismiss = { dialog = null },
                onConfirm = {
                    dialog = null
                    scope.launch {
                        busy = true
                        val decoded = withContext(Dispatchers.IO) { WifiBackup.decode(open.bytes, importPassword) }
                        busy = false
                        if (decoded is WifiBackup.Decoded.Networks) {
                            importNetworks(decoded.networks)
                        } else {
                            importFailed("import failed with a password: $decoded")
                        }
                    }
                },
            )
    }
}

private sealed interface WifiDialog {
    data class Forget(val network: WifiRow) : WifiDialog

    data object ForgetAll : WifiDialog

    data object Export : WifiDialog

    class ImportPassword(val bytes: ByteArray) : WifiDialog
}

private fun exportMessage(
    context: Context,
    uri: Uri,
    rows: List<WifiBackup.Network>,
    format: WifiBackup.Format,
    password: String,
): String {
    val bytes = WifiBackup.encode(rows, format, password)
    if (!writeFile(context, uri, bytes)) {
        return context.getString(R.string.wifi_backup_unwritable)
    }
    return context.resources.getQuantityString(R.plurals.wifi_backup_exported, rows.size, rows.size)
}

private fun forgetMessage(resources: Resources, ssid: String, forgot: Boolean): String =
    if (forgot) {
        resources.getString(R.string.wifi_passwords_forgot, ssid)
    } else {
        resources.getString(R.string.wifi_passwords_action_failed)
    }

private fun toggled(revealed: Set<String>, ssid: String): Set<String> =
    if (ssid in revealed) revealed - ssid else revealed + ssid

private fun connectMessage(resources: Resources, network: WifiRow, joined: WifiControl.Join): String =
    when (joined) {
        WifiControl.Join.CONNECTED -> resources.getString(R.string.wifi_passwords_connected_toast, network.ssid)
        WifiControl.Join.RADIO_OFF -> resources.getString(R.string.wifi_passwords_wifi_off)
        WifiControl.Join.FAILED -> resources.getString(R.string.wifi_passwords_action_failed)
    }

/** Matching rows, the joined network first, then by name. */
private fun wifiRows(
    items: List<WifiPasswords.SavedNetwork>,
    query: String,
    connected: String?,
    ids: Map<String, Int>,
): List<WifiRow> =
    items
        .filter { query.isBlank() || it.ssid.contains(query, ignoreCase = true) }
        .sortedWith(compareBy({ it.ssid != connected }, { it.ssid.lowercase() }))
        .map {
            WifiRow(
                ssid = it.ssid,
                password = it.password,
                security = it.security,
                id = ids[it.ssid.lowercase()],
            )
        }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WifiTopBar(
    busy: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onForgetAll: () -> Unit,
) {
    var actionsMenu by remember { mutableStateOf(false) }
    DetailTopBar(stringResource(R.string.tab_wifi_passwords), onBack) {
        IconAction(
            Icons.Outlined.Refresh,
            contentDescription = stringResource(R.string.device_refresh),
            onClick = onRefresh,
        )
        fun closing(action: () -> Unit): () -> Unit = {
            actionsMenu = false
            action()
        }
        IconMenu(
            icon = Icons.Outlined.MoreVert,
            contentDescription = stringResource(R.string.all_networks),
            expanded = actionsMenu,
            onExpandedChange = { actionsMenu = it },
        ) {
            MenuItem(stringResource(R.string.wifi_backup_export), onClick = closing(onExport), enabled = !busy)
            MenuItem(stringResource(R.string.wifi_backup_import), onClick = closing(onImport), enabled = !busy)
            MenuItem(
                stringResource(R.string.wifi_passwords_forget_all),
                onClick = closing(onForgetAll),
                enabled = !busy,
            )
        }
    }
}

@Composable
private fun ColumnScope.NetworkList(
    items: List<WifiPasswords.SavedNetwork>,
    query: String,
    onQuery: (String) -> Unit,
    connected: String?,
    radioOff: Boolean,
    ids: Map<String, Int>,
    revealed: Set<String>,
    onToggleReveal: (String) -> Unit,
    busy: Boolean,
    menuFor: String?,
    onMenuFor: (String?) -> Unit,
    onConnect: (WifiRow) -> Unit,
    onForget: (WifiRow) -> Unit,
    bottomPadding: Dp,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    if (items.isEmpty()) {
        EmptyMessage(stringResource(R.string.wifi_passwords_empty))
        return
    }

    val rows = wifiRows(items, query, connected, ids)

    SearchField(
        query = query,
        onQueryChange = onQuery,
        hint = stringResource(R.string.wifi_passwords_search_hint),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )

    if (radioOff) {
        Text(
            text = stringResource(R.string.wifi_passwords_wifi_off_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }

    if (rows.isEmpty()) {
        EmptyMessage(stringResource(R.string.wifi_passwords_no_match))
        return
    }

    ScrollingList(
        bottomPadding = bottomPadding,
        modifier = Modifier.fillMaxWidth().weight(1f),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                top = 4.dp,
                end = 16.dp,
                bottom = bottomPadding,
            ),
        spacing = 13.dp,
    ) {
        items(rows, key = { it.ssid }) { network ->
            val label = stringResource(R.string.tab_wifi_passwords)
            NetworkCard(
                network = network,
                connected = network.ssid == connected,
                revealed = network.ssid in revealed,
                busy = busy,
                menuOpen = menuFor == network.ssid,
                onToggleReveal = { onToggleReveal(network.ssid) },
                onCopy = {
                    if (copyPassword(context, label, network.password)) {
                        toast(context, resources.getString(R.string.toast_copied_to_clipboard))
                    }
                },
                onMenu = { open -> onMenuFor(if (open) network.ssid else null) },
                onConnect = {
                    onMenuFor(null)
                    onConnect(network)
                },
                onForget = {
                    onMenuFor(null)
                    onForget(network)
                },
            )
        }
    }
}

@Composable
private fun NetworkCard(
    network: WifiRow,
    connected: Boolean,
    revealed: Boolean,
    busy: Boolean,
    menuOpen: Boolean,
    onToggleReveal: () -> Unit,
    onCopy: () -> Unit,
    onMenu: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onForget: () -> Unit,
) {
    SegmentedCard {
        SegmentedListItem(
            headlineContent = { Text(network.ssid) },
            leadingContent = { Icon(Icons.Outlined.Wifi, contentDescription = null) },
            // Actions under the name, not beside it, so a long name does not wrap for them.
            supportingContent = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PasswordLine(
                        password = network.password,
                        security = network.security,
                        revealed = revealed,
                        connected = connected,
                        modifier = Modifier.weight(1f),
                    )

                    if (network.password.isNotEmpty()) {
                        IconAction(
                            if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription =
                                stringResource(
                                    if (revealed) R.string.wifi_passwords_hide else R.string.wifi_passwords_show
                                ),
                            onClick = onToggleReveal,
                        )

                        IconAction(
                            Icons.Outlined.ContentCopy,
                            contentDescription = stringResource(R.string.wifi_passwords_copy),
                            onClick = onCopy,
                        )
                    }

                    IconMenu(
                        icon = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(R.string.wifi_passwords_actions),
                        expanded = menuOpen,
                        onExpandedChange = onMenu,
                        enabled = network.id != null,
                    ) {
                        MenuItem(
                            stringResource(R.string.connect),
                            onClick = onConnect,
                            enabled = !busy && !connected,
                        )
                        MenuItem(
                            stringResource(R.string.wifi_passwords_forget),
                            onClick = onForget,
                            enabled = !busy,
                        )
                    }
                }
            },
            centerSlots = true,
        )
    }
}

@Composable
private fun ExportDialog(
    format: WifiBackup.Format,
    onFormat: (WifiBackup.Format) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConfirmDialog(title = stringResource(R.string.wifi_backup_export), onDismiss = onDismiss, onConfirm = onConfirm) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.wifi_backup_export_message),
                style = MaterialTheme.typography.bodySmall,
            )
            WifiBackup.Format.entries.forEach { entry ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = format == entry, onClick = { onFormat(entry) })
                    Text(
                        stringResource(
                            if (entry == WifiBackup.Format.PLAIN) {
                                R.string.wifi_backup_format_plain
                            } else {
                                R.string.wifi_backup_format_compressed
                            }
                        )
                    )
                }
            }
            OutlinedTextField(
                value = password,
                onValueChange = onPassword,
                singleLine = true,
                label = { Text(stringResource(R.string.wifi_backup_password)) },
                supportingText = {
                    Text(stringResource(R.string.wifi_backup_password_hint))
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ImportPasswordDialog(
    password: String,
    onPassword: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ConfirmDialog(title = stringResource(R.string.wifi_backup_password), onDismiss = onDismiss, onConfirm = onConfirm) {
        OutlinedTextField(
            value = password,
            onValueChange = onPassword,
            singleLine = true,
            label = { Text(stringResource(R.string.wifi_backup_password)) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PasswordLine(
    password: String,
    security: String,
    revealed: Boolean,
    connected: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text =
                when {
                    password.isEmpty() -> stringResource(R.string.wifi_passwords_none)
                    revealed -> breakable(password)
                    // A fixed length: the key's own would be a hint.
                    else -> MASK
                },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (revealed) FontFamily.Monospace else FontFamily.Default,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (revealed) 3 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )

        // Hidden beside a revealed key, which would otherwise wrap every few characters.
        if (!revealed) {
            Text(
                text = security,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (connected) {
                Text(
                    text = stringResource(R.string.wifi_passwords_connected),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private const val MASK = "••••••••"

private const val BREAK_OPPORTUNITY = "\u200B"

private const val BREAK_EVERY = 4

/** Zero-width spaces give an unbroken key somewhere to wrap; only the drawn text has them, never the copy. */
internal fun breakable(password: String): String = password.chunked(BREAK_EVERY).joinToString(BREAK_OPPORTUNITY)

private fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

private const val TAG = "WifiBackup"

/** The export is gzip or ciphertext, not JSON. */
private const val EXPORT_MIME = "application/octet-stream"

private fun writeFile(context: Context, uri: Uri, bytes: ByteArray): Boolean =
    runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null
        }
        .getOrDefault(false)

private fun readFile(context: Context, uri: Uri): ByteArray? =
    runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
        .getOrNull()

/** Marked sensitive, so the system does not preview the key or keep it in clipboard history. */
private fun copyPassword(context: Context, label: String, value: String): Boolean =
    runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false

            val clip = ClipData.newPlainText(label, value)
            clip.description.extras =
                PersistableBundle().apply {
                    // An inlined string: releases before 13 carry it unread, which is harmless.
                    //noinspection InlinedApi
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            clipboard.setPrimaryClip(clip)
            true
        }
        .getOrDefault(false)
