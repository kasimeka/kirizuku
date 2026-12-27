package moe.shizuku.manager.toolbox.accessibility

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.ListedUse
import moe.shizuku.manager.ext.settings.shown
import moe.shizuku.manager.ui.component.AppIcon

private sealed interface InstalledServices {
    data object Loading : InstalledServices

    data class Loaded(val labels: Map<AccessibilityServiceId, String>) : InstalledServices
}

/** The accessibility services that an extension's manifest lists, for the user to read before agreeing. */
@Composable
internal fun ListedServices(services: Map<AccessibilityServiceId, ListedUse>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val installed by
        produceState<InstalledServices>(InstalledServices.Loading) {
            value =
                withContext(Dispatchers.IO) {
                    InstalledServices.Loaded(AccessibilitySettings.installed(context).associate { it.id to it.label })
                }
        }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        services.entries
            .sortedBy { it.key }
            .forEach { (id, use) ->
                val (title, detail) =
                    when (val loaded = installed) {
                        InstalledServices.Loading -> id.toString() to ""
                        is InstalledServices.Loaded ->
                            loaded.labels[id]?.let { it to id.packageName.value }
                                ?: (id.toString() to stringResource(R.string.foreground_app_missing))
                    }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(id.packageName.value)
                    Column {
                        Text(title, style = MaterialTheme.typography.bodyMedium)
                        listOf(detail, use.shown())
                            .filter { it.isNotEmpty() }
                            .forEach {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                    }
                }
            }
    }
}
