package moe.shizuku.manager.toolbox.install

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import java.io.File

internal const val PACKAGE_MIME = "application/vnd.android.package-archive"
internal const val GENERIC_MIME = "application/octet-stream"

/** Deprecated in the SDK, still sent by file managers that open an APK as an install. */
internal const val ACTION_INSTALL_PACKAGE = "android.intent.action.INSTALL_PACKAGE"

private val PACKAGE_ACTIONS =
    setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, ACTION_INSTALL_PACKAGE)

fun acceptsPackageOpen(action: String?, mime: String?, name: String?): Boolean {
    if (action !in PACKAGE_ACTIONS) return false
    if (mime == PACKAGE_MIME) return true
    if (mime != GENERIC_MIME) return false
    return name != null && isInstallerPackage(name)
}

internal data class IncomingPackages(val paths: List<String>, val unread: List<String>)

internal fun receivePackages(context: Context, intent: Intent): IncomingPackages {
    val mime = intent.type
    val paths = ArrayList<String>()
    val unread = ArrayList<String>()
    for (uri in packageUris(intent)) {
        val name = displayName(context, uri) ?: uri.lastPathSegment ?: "package.apk"
        val type = mime ?: context.contentResolver.getType(uri)
        val accepted =
            acceptsPackageOpen(intent.action, type, name) ||
                acceptsPackageOpen(intent.action, type, uri.lastPathSegment)
        if (!accepted) {
            unread += name
            continue
        }
        val copied = copyToCache(context, uri, name)
        if (copied == null) unread += name else paths += copied
    }
    return IncomingPackages(paths, unread)
}

internal fun packageUris(intent: Intent): List<Uri> =
    when (intent.action) {
        Intent.ACTION_VIEW,
        ACTION_INSTALL_PACKAGE -> listOfNotNull(intent.data)
        Intent.ACTION_SEND ->
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

internal fun rejectedOpenName(context: Context, intent: Intent): String {
    val uri = packageUris(intent).firstOrNull() ?: return "file"
    return displayName(context, uri) ?: uri.lastPathSegment ?: "file"
}

internal fun intentAccepted(context: Context, intent: Intent): Boolean {
    val uris = packageUris(intent)
    if (uris.isEmpty()) return false
    return uris.any { uri ->
        val type = intent.type ?: context.contentResolver.getType(uri)
        acceptsPackageOpen(intent.action, type, displayName(context, uri)) ||
            acceptsPackageOpen(intent.action, type, uri.lastPathSegment)
    }
}

internal const val MAX_OPEN_COPIES = 16

private fun copyToCache(context: Context, uri: Uri, name: String): String? =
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

internal fun displayName(context: Context, uri: Uri): String? =
    runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
        }
        .getOrNull()
