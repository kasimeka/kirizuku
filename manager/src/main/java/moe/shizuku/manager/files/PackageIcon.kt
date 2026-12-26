package moe.shizuku.manager.files

import android.content.res.Resources
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSources
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.FileInputStream
import moe.shizuku.manager.ShizukuApplication

private const val FRAMEWORK_PACKAGE = "android"

/** Read through [apk], as the package manager only takes a path, which this app may not be allowed to open. */
internal fun packageIcon(apk: ParcelFileDescriptor, sidePx: Int): Bitmap? {
    val icon = iconId(apk) ?: return null
    return ResourcesProvider.loadFromApk(apk).use { provider ->
        val loader = ResourcesLoader().apply { addProvider(provider) }
        val resources = bareResources().apply { addLoaders(loader) }
        try {
            val theme = resources.newTheme().apply { applyStyle(android.R.style.Theme_DeviceDefault, true) }
            val drawable = resources.getDrawable(icon, theme)
            createBitmap(sidePx, sidePx).also {
                drawable.setBounds(0, 0, sidePx, sidePx)
                drawable.draw(Canvas(it))
            }
        } finally {
            resources.removeLoaders(loader)
            // A provider that a loader still has cannot be closed.
            loader.clearProviders()
        }
    }
}

private fun iconId(apk: ParcelFileDescriptor): Int? =
    FileInputStream(apk.fileDescriptor).channel.let { channel ->
        val manifest = ApkUtils.getAndroidManifest(DataSources.asDataSource(channel))
        val bytes = ByteArray(manifest.remaining()).also(manifest::get)
        AndroidManifestBlock.load(bytes.inputStream()).iconResourceId.takeIf { it != 0 }
    }

/**
 * The system's own, without an app's, whose ids would be taken for those of the APK. A package context does not do: the
 * one for "android" has the resources of this app.
 */
private fun bareResources(): Resources =
    ShizukuApplication.appContext.packageManager.run {
        getResourcesForApplication(getApplicationInfo(FRAMEWORK_PACKAGE, 0))
    }
