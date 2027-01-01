package moe.shizuku.manager.ui.component

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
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
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.userPackageOrOwn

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
    AppIcon(pi.userPackageOrOwn()) { pi.applicationInfo?.loadIcon(packageManager) }
}

@Composable fun AppIcon(packageName: String) = AppIcon(UserPackage.own(packageName))

@Composable
fun AppIcon(app: UserPackage) {
    val context = LocalContext.current
    AppIcon(app) {
        // Its own package manager first, which costs no call through Shizuku but may not see the app.
        val info = InstalledPackages.local(context, app, 0) ?: InstalledPackages.one(context, app, 0)
        info?.applicationInfo?.loadIcon(context.packageManager)
    }
}

@Composable
private fun AppIcon(app: UserPackage, load: () -> Drawable?) {
    val packageManager = LocalContext.current.packageManager
    val icon by
        produceState<LoadedIcon>(LoadedIcon.Loading, app) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                            load()
                                ?.let { packageManager.markedFor(app.user, it) }
                                ?.toBitmap(ICON_SIZE_PX, ICON_SIZE_PX)
                                ?.asImageBitmap()
                        }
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

/**
 * With the mark that Android gives a profile's apps, such as a work profile's briefcase. Another person's user has
 * none, and Android refuses to tell for some.
 */
private fun PackageManager.markedFor(user: UserId, icon: Drawable): Drawable =
    if (user.isSelf()) icon else runCatching { getUserBadgedIcon(icon, user.handle()) }.getOrDefault(icon)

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
