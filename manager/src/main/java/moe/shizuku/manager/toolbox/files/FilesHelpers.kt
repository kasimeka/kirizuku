package moe.shizuku.manager.toolbox.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import moe.shizuku.manager.ext.api.PickedUris
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.manifest.OpenAction
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.log.FilesEvent
import moe.shizuku.manager.log.FilesWhat
import moe.shizuku.manager.log.Log

private const val PREVIEW_LIMIT = 64 * 1024

internal val FILE_ROOTS: Set<String> by lazy {
    // Host JVM unit tests return null from Environment.getExternalStorageDirectory().
    @Suppress("SdCardPath") val sdcard = Environment.getExternalStorageDirectory()?.path ?: "/sdcard"
    setOf(
        sdcard,
        "$sdcard/Android/data",
        "$sdcard/Android/obb",
        "/data/local/tmp",
        "/system",
        "/",
    )
}

internal fun upFrom(path: String): String? = if (path in FILE_ROOTS) null else File(path).parent

internal fun joinPath(parent: String, child: String): String =
    if (parent.endsWith('/')) parent + child else "$parent/$child"

internal fun defaultArchiveName(paths: List<String>): String =
    when {
        paths.isEmpty() -> "archive"
        paths.size == 1 -> File(paths.single()).name.ifBlank { "archive" }
        else -> "${paths.size} items"
    }

internal fun ensureZipSuffix(name: String): String = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"

internal fun fileKindIconName(kind: FileKind): String =
    when (kind) {
        FileKind.FOLDER -> "outlined.folder"
        FileKind.IMAGE -> "outlined.image"
        FileKind.VIDEO -> "outlined.movie"
        FileKind.AUDIO -> "outlined.music_note"
        FileKind.ARCHIVE -> "outlined.folder_zip"
        FileKind.PACKAGE -> "outlined.android"
        FileKind.DOCUMENT -> "outlined.description"
        FileKind.CODE -> "outlined.code"
        FileKind.FONT -> "outlined.text_fields"
        FileKind.OTHER -> "outlined.insert_drive_file"
    }

private enum class SizeUnit(val label: String, val bytes: Long) {
    GIGABYTE("GB", 1_000_000_000L),
    MEGABYTE("MB", 1_000_000L),
    KILOBYTE("KB", 1_000L),
}

internal fun sizeText(bytes: Long): String {
    val unit = SizeUnit.entries.firstOrNull { bytes >= it.bytes } ?: return "$bytes B"
    return String.format(Locale.US, "%.1f %s", bytes.toDouble() / unit.bytes, unit.label)
}

internal fun formatFileDetail(entry: PrivilegedFiles.Entry): String =
    if (entry.directory) {
        ""
    } else {
        "${sizeText(entry.size)} · ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(entry.modified))}"
    }

/** The files that the user opened in another app, which may hand them back to an extension here. */
internal val handedOut = PickedUris()

/**
 * Opens a file in another app as a [mimeType], the user's default for that unless they [choose]. False when no app
 * takes it: asking first would need to see every app, where starting one does not.
 */
internal fun openFileWith(
    context: Context,
    path: String,
    name: String,
    mimeType: String,
    choose: Boolean,
): Boolean {
    val uri = PrivilegedFileProvider.uriOf(context, path, mimeType)
    val view =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    // Android goes by the type alone, so an extension's app may claim a file that the extension refuses for its name.
    val refusing = ExtensionApps.refusing(context, OpenAction.VIEW, mimeType, name)
    val claimed = refusing.any {
        Intent(view).setPackage(it.packageName).resolveActivity(context.packageManager) != null
    }
    handedOut.add(listOf(uri.toString()))
    val intent =
        if (choose || claimed) {
            Intent.createChooser(view, null)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, refusing.toTypedArray())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            view
        }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        // An app may claim the type with an activity that it does not let others start.
        false
    }
}

/** [bytes] as text that saves back to the same bytes, or null when they are not UTF-8 text. */
internal fun editableText(bytes: ByteArray): String? {
    if (0.toByte() in bytes) return null
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

internal sealed interface FilePreview {
    data class Shown(val text: String, val truncated: Boolean) : FilePreview

    data object Binary : FilePreview

    data object Unreadable : FilePreview
}

internal fun loadPreview(path: String): FilePreview =
    try {
        ParcelFileDescriptor.AutoCloseInputStream(FilesBackend.openRead(path)).use(::previewOf)
    } catch (_: Exception) {
        Log.event(FilesEvent(FilesWhat.NO_PREVIEW))
        FilePreview.Unreadable
    }

private fun previewOf(input: InputStream): FilePreview {
    val buffer = ByteArray(PREVIEW_LIMIT)
    var filled = 0
    while (filled < buffer.size) {
        val read = input.read(buffer, filled, buffer.size - filled)
        if (read <= 0) break
        filled += read
    }
    val head = buffer.copyOf(filled)
    return if (0.toByte() in head) {
        FilePreview.Binary
    } else {
        FilePreview.Shown(head.toString(Charsets.UTF_8), truncated = head.size == PREVIEW_LIMIT)
    }
}
