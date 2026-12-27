package moe.shizuku.manager.ui.screen

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.app.AppChange
import moe.shizuku.manager.ext.app.ExtensionAppPart
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.app.mainPart
import moe.shizuku.manager.ext.app.parts
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem

/** One thing that an extension's app does, in words that say what the switch changes on the phone. */
@Composable
internal fun ExtensionAppPartRow(
    app: ExtensionApp,
    part: ExtensionAppPart,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val (icon, title, detail) =
        when (part) {
            ExtensionAppPart.ICON -> Triple(Icons.Outlined.Home, R.string.ext_app_icon, R.string.ext_app_icon_desc)
            ExtensionAppPart.OPEN_WITH ->
                Triple(Icons.Outlined.OpenInNew, R.string.ext_app_open_with, R.string.ext_app_open_with_desc)
        }
    SegmentedListItem(
        centerSlots = true,
        leadingContent = { Icon(icon, contentDescription = null) },
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(detail, app.name)) },
        switchState = checked,
        onSwitchChange = onCheckedChange,
    )
}

/** Asks which parts of their apps the user wants, before anything of them is installed. */
@Composable
internal fun ExtensionAppDialog(
    manifests: List<ExtensionManifest>,
    onDismiss: () -> Unit,
    onConfirm: (Map<ExtensionId, Set<ExtensionAppPart>>) -> Unit,
) {
    val apps = manifests.mapNotNull { manifest -> manifest.app?.let { manifest.id to it } }
    var chosen by remember(manifests) { mutableStateOf(apps.associate { (id, app) -> id to setOf(app.mainPart) }) }
    ConfirmDialog(
        title = stringResource(R.string.ext_app_offer_title),
        confirmLabel = stringResource(R.string.ext_app_offer_confirm),
        dismissLabel = stringResource(R.string.ext_app_offer_dismiss),
        onDismiss = onDismiss,
        onConfirm = { onConfirm(chosen) },
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.ext_app_offer_message))
            apps.forEach { (id, app) ->
                val parts = chosen.getValue(id)
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    app.parts.forEach { part ->
                        item {
                            ExtensionAppPartRow(app, part, checked = part in parts) { wanted ->
                                chosen = chosen + (id to if (wanted) parts + part else parts - part)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Says so when the phone did not take the change. */
internal suspend fun chooseExtensionApp(
    context: Context,
    manifest: ExtensionManifest,
    parts: Set<ExtensionAppPart>,
) {
    val change = ExtensionApps.choose(context, manifest, parts)
    if (change is AppChange.Failed) Toast.makeText(context, change.reason, Toast.LENGTH_LONG).show()
}
