package moe.shizuku.manager.ext.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ListedUse

/** The settings that an extension's manifest lists, for the user to read before agreeing. */
@Composable
internal fun ListedSettings(settings: Map<AndroidSetting, ListedUse>, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        settings.entries
            .sortedBy { it.key }
            .forEach { (setting, use) ->
                Column {
                    Text(setting.toString(), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        use.shown(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
    }
}

@Composable
internal fun ListedUse.shown(): String =
    when (this) {
        ListedUse.READ -> stringResource(R.string.listed_use_read)
        ListedUse.CHANGE -> stringResource(R.string.listed_use_change)
    }
