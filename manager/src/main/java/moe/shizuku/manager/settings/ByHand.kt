package moe.shizuku.manager.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import moe.shizuku.manager.R
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.WithTooltip

private val BY_HAND = listOf(R.string.by_hand_home_screen, R.string.by_hand_kish, R.string.by_hand_automations)

/** What holds this app's package name where no backup reaches. */
@Composable
internal fun ByHandList() {
    BY_HAND.forEach { ByHandItem(stringResource(it)) }
}

@Composable
private fun ByHandItem(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", style = MaterialTheme.typography.bodyMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** For as long as the app that this one took over from is there, as without Shizuku it cannot remove itself. */
@Composable
internal fun RemoveOldApp(packageName: String) {
    val context = LocalContext.current
    var isThere by remember { mutableStateOf(context.hasSameSigner(packageName)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { isThere = context.hasSameSigner(packageName) }
    if (isThere) {
        ByHandItem(stringResource(R.string.by_hand_remove_old, packageName))
        PillButton(onClick = { context.askToUninstall(packageName) }) { Text(stringResource(R.string.uninstall)) }
    }
}

@Composable
internal fun PackageNameRow(label: String, packageName: String) {
    val context = LocalContext.current
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(packageName, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        }
        val copyLabel = stringResource(R.string.copy_package_name)
        WithTooltip(label = copyLabel) {
            IconButton(onClick = { copy(context, packageName) }) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = copyLabel)
            }
        }
    }
}

private fun copy(context: Context, packageName: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(packageName, packageName))
    Toast.makeText(context, R.string.toast_copied_to_clipboard, Toast.LENGTH_SHORT).show()
}
