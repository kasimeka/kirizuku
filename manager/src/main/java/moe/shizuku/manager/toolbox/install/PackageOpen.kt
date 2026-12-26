package moe.shizuku.manager.toolbox.install

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import moe.shizuku.manager.files.PrivatePaths

internal data class IncomingPackages(val paths: List<String>, val unread: List<String>)

internal const val MAX_OPEN_COPIES = 16

internal fun copyToCache(context: Context, uri: Uri, name: String): String? =
    runCatching {
            trimOpenCopies(context.cacheDir)
            val safe = name.substringAfterLast('/').ifBlank { "package.apk" }
            val dir = File(context.cacheDir, "open-${System.nanoTime()}").apply { mkdirs() }
            val target = File(dir, safe)
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target.absolutePath
        }
        .getOrNull()

internal fun trimOpenCopies(cacheDir: File) {
    val dirs =
        cacheDir.listFiles { file -> file.isDirectory && file.name.startsWith("open-") }?.sortedBy { it.lastModified() }
            ?: return
    dirs.dropLast(MAX_OPEN_COPIES - 1).forEach { it.deleteRecursively() }
}

/** Whether an extension may name [path]: anything but this app's data, or a package that was opened with this app. */
internal fun mayInstallFrom(context: Context, path: String): Boolean {
    val openedCopies = Regex(Regex.escape(context.cacheDir.canonicalPath) + "/open-\\d+/[^/]+")
    return openedCopies.matches(File(path).canonicalPath) || !PrivatePaths.isInside(path)
}

internal fun displayName(context: Context, uri: Uri): String? =
    runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
        }
        .getOrNull()
