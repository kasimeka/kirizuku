package moe.shizuku.manager.toolbox.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.IOException
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.start.liveServerKind
import rikka.shizuku.server.PowerLevel

/** An address that does not say where it was made, as those of older versions, has no more than ADB's. */
internal fun mayBeRead(madeAt: PowerLevel?, now: PowerLevel): Boolean =
    now == PowerLevel.ADB || madeAt == PowerLevel.ROOT

/**
 * Hands a privileged file to another app.
 *
 * A file manager that can only look at a file is not much of one: the reason to open
 * `Android/data/com.game/files/save.dat` is to do something with it, and that means handing it to whatever app owns
 * that kind of file. The usual way is `FileProvider`, and it does not work here: it opens the path in *this* process,
 * and this process is the one that cannot read it. The descriptor exists on the other side of the binder, in the
 * shell's process.
 *
 * So this is a provider of our own whose [openFile] does nothing but ask for that descriptor. The platform calls it in
 * our process, we ask [FilesBackend] for an fd, and the fd we hand back was opened by the shell - which is exactly the
 * point. The receiving app reads a file it has no business being able to read, through a grant that lasts as long as
 * the intent does.
 *
 * Read-only on purpose, and narrow: an address is good for what Shizuku could read when it was made, so one from before
 * Shizuku ran as root is refused while it does.
 */
class PrivilegedFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // Writing through a grant is a different decision from reading through one, and nothing
        // this app offers needs it yet.
        if (mode != "r") throw FileNotFoundException("this provider only reads")

        val path = uri.path?.takeIf { it.length > 1 } ?: throw FileNotFoundException("no path in $uri")

        return try {
            if (!uri.mayBeReadNow()) throw FileNotFoundException("handed out before Shizuku ran as root")
            FilesBackend.openRead(path)
        } catch (e: IOException) {
            // The platform's own refusal is the message worth passing on: "permission denied" says
            // what happened, where a generic failure would not.
            throw FileNotFoundException(e.message).apply { initCause(e) }
        } catch (e: SecurityException) {
            throw FileNotFoundException(e.message).apply { initCause(e) }
        }
    }

    /**
     * What the file is, for anything that asks the provider rather than the intent.
     *
     * Not null, which is the usual answer for a provider that serves files without knowing what they are: a null here
     * is indistinguishable from "no idea", and the system's own resolver falls back to offering every app on the phone,
     * an image viewer included, for a file whose type it could not name.
     */
    override fun getType(uri: Uri): String =
        uri.getQueryParameter(TYPE_PARAMETER) ?: mimeOf(uri.path?.substringAfterLast('/').orEmpty())

    /** Name and size, which apps ask for before they open a file and often fail without. */
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val path = uri.path.orEmpty()
        val row = columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> path.substringAfterLast('/')
                OpenableColumns.SIZE ->
                    if (uri.mayBeReadNow()) runCatching { FilesBackend.statRich(path) }.getOrNull()?.size else null
                else -> null
            }
        }
        return MatrixCursor(columns, 1).apply { addRow(row) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read only")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("read only")

    companion object {
        private const val TYPE_PARAMETER = "type"
        private const val LEVEL_PARAMETER = "level"

        internal fun levelNow(): PowerLevel = if (liveServerKind() == ROOT) PowerLevel.ROOT else PowerLevel.ADB

        internal fun Uri.mayBeReadNow(): Boolean =
            mayBeRead(madeAt = PowerLevel.fromWire(getQueryParameter(LEVEL_PARAMETER)), now = levelNow())

        /** Many apps ask the provider for the type and not the intent, so the address carries what the user chose. */
        fun uriOf(context: Context, path: String, mimeType: String): Uri =
            Uri.Builder()
                .scheme("content")
                .authority("${context.packageName}.files")
                .path(path)
                .appendQueryParameter(TYPE_PARAMETER, mimeType)
                // A grant is for the whole address, so nobody can change this and keep it.
                .appendQueryParameter(LEVEL_PARAMETER, levelNow().wire)
                .build()
    }
}
