package moe.shizuku.manager.ext.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import java.util.concurrent.ConcurrentHashMap
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.FileHandler
import moe.shizuku.manager.ext.manifest.OpenAction
import moe.shizuku.manager.ext.stored.ExtensionFiles
import moe.shizuku.manager.toolbox.files.handedOut
import moe.shizuku.manager.toolbox.install.displayName

internal data class OpenedFile(val uri: String, val name: String, val mimeType: String?)

internal data class OpenedFiles(val action: OpenAction, val files: List<OpenedFile>, val refused: List<String>)

/** What each extension was opened with and has not asked for yet. The last ones count. */
internal object OpenedInbox {
    private val waiting = ConcurrentHashMap<ExtensionId, OpenedFiles>()

    fun put(extension: ExtensionId, opened: OpenedFiles) = waiting.set(extension, opened)

    /** Each is handed out once. */
    fun take(extension: ExtensionId): OpenedFiles? = waiting.remove(extension)
}

/** Splits [files] by whether one of [handlers] covers them. */
internal fun sortOpened(action: OpenAction, files: List<OpenedFile>, handlers: List<FileHandler>): OpenedFiles {
    val (accepted, refused) = files.partition { file -> handlers.any { it.accepts(action, file.mimeType, file.name) } }
    return OpenedFiles(action, accepted, refused.map { it.name })
}

internal const val OPENED_MAX = 64

/** Null when [intent] opens no file. */
internal fun readOpened(context: Context, intent: Intent, handlers: List<FileHandler>): OpenedFiles? {
    val action = OpenAction.entries.firstOrNull { intent.action in it.intentActions } ?: return null
    val files =
        openedUris(action, intent)
            .filter {
                it.scheme == ContentResolver.SCHEME_CONTENT && (!isOwn(context, it) || it.toString() in handedOut)
            }
            .take(OPENED_MAX)
            .map { uri ->
                OpenedFile(
                    uri = uri.toString(),
                    name = displayName(context, uri) ?: uri.lastPathSegment ?: uri.toString(),
                    // The sender's type stands for all of its files, and may be a family of types.
                    mimeType = intent.type?.takeUnless { '*' in it } ?: context.contentResolver.getType(uri),
                )
            }
    return sortOpened(action, files, handlers)
}

/** Null when [intent] names no file of [extension]'s own. */
internal fun readOwn(context: Context, intent: Intent, extension: ExtensionId): OpenedFiles? {
    val found = ExtensionFiles.find(context, extension, intent.dataString.orEmpty()) ?: return null
    val file =
        ExtensionFiles.uriOf(context, found).let {
            OpenedFile(it.toString(), found.name, context.contentResolver.getType(it))
        }
    return OpenedFiles(OpenAction.VIEW, listOf(file), refused = emptyList())
}

/** Another app that names one of this app's own documents would have this app read it out. */
private fun isOwn(context: Context, uri: Uri): Boolean =
    uri.authority.orEmpty().substringAfterLast('@').startsWith("${context.packageName}.")

private fun openedUris(action: OpenAction, intent: Intent): List<Uri> =
    when (action) {
        OpenAction.VIEW,
        OpenAction.INSTALL -> listOfNotNull(intent.data)
        OpenAction.SHARE ->
            if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else {
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            }
    }
