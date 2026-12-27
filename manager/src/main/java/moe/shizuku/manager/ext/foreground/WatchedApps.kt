package moe.shizuku.manager.ext.foreground

import android.content.pm.PackageManager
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
import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.ui.component.AppIcon

private sealed interface WatchedApp {
    data object Loading : WatchedApp

    data object Missing : WatchedApp

    data class Installed(val label: String) : WatchedApp
}

/** The apps that an extension's manifest lists, for the user to read before agreeing. */
@Composable
internal fun WatchedApps(apps: Set<PackageName>, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        apps.forEach { WatchedAppRow(it.value) }
    }
}

@Composable
private fun WatchedAppRow(packageName: String) {
    val packageManager = LocalContext.current.packageManager
    val app by
        produceState<WatchedApp>(WatchedApp.Loading, packageName) {
            value = withContext(Dispatchers.IO) { packageManager.watchedApp(packageName) }
        }
    val (title, detail) =
        when (val shown = app) {
            WatchedApp.Loading -> packageName to ""
            WatchedApp.Missing -> packageName to stringResource(R.string.foreground_app_missing)
            is WatchedApp.Installed -> shown.label to packageName
        }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(packageName)
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun PackageManager.watchedApp(packageName: String): WatchedApp =
    try {
        WatchedApp.Installed(getApplicationInfo(packageName, 0).loadLabel(this).toString())
    } catch (_: PackageManager.NameNotFoundException) {
        WatchedApp.Missing
    }
