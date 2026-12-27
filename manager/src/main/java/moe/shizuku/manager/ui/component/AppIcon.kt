package moe.shizuku.manager.ui.component

import android.content.pm.PackageInfo
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val IconSize = 40.dp
private const val ICON_SIZE_PX = 96

private sealed interface LoadedIcon {
    data object Loading : LoadedIcon

    /** The app has none that can be read, as one that is only in another user's profile. */
    data object Missing : LoadedIcon

    data class Ready(val bitmap: ImageBitmap) : LoadedIcon
}

@Composable
fun AppIcon(pi: PackageInfo) {
    val packageManager = LocalContext.current.packageManager
    AppIcon(pi.packageName) { pi.applicationInfo?.loadIcon(packageManager) }
}

@Composable
fun AppIcon(packageName: String) {
    val packageManager = LocalContext.current.packageManager
    AppIcon(packageName) { packageManager.getApplicationIcon(packageName) }
}

@Composable
private fun AppIcon(packageName: String, load: () -> Drawable?) {
    val icon by
        produceState<LoadedIcon>(LoadedIcon.Loading, packageName) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching { load()?.toBitmap(ICON_SIZE_PX, ICON_SIZE_PX)?.asImageBitmap() }
                        .getOrNull()
                        ?.let(LoadedIcon::Ready) ?: LoadedIcon.Missing
                }
        }
    when (val shown = icon) {
        LoadedIcon.Loading -> Spacer(modifier = Modifier.size(IconSize))
        LoadedIcon.Missing -> MissingAppIcon()
        is LoadedIcon.Ready ->
            Image(bitmap = shown.bitmap, contentDescription = null, modifier = Modifier.size(IconSize))
    }
}

@Composable
private fun MissingAppIcon() {
    Box(
        modifier =
            Modifier.size(IconSize)
                .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Android,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(24.dp),
        )
    }
}
