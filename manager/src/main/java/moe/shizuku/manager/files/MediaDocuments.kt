package moe.shizuku.manager.files

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.IContentProvider
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ServiceManager
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.webkit.MimeTypeMap
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.UUID
import moe.shizuku.manager.users.UserId
import rikka.hidden.compat.ActivityManagerApis

private const val SHELL_PACKAGE = "com.android.shell"
private const val ANY_TYPE = "application/octet-stream"

/** FileColumns.FORMAT, hidden from the SDK, and MtpConstants.FORMAT_ASSOCIATION, which a folder has there. */
private const val FORMAT = "format"
private const val FORMAT_FOLDER = 0x3001
private const val MS_PER_SECOND = 1000L

/**
 * [UserDocuments] over Android's media provider, for a process that is the shell or root. It lists every file of the
 * shared storage, whatever its type. The documents provider would do too, but Android 17 is the first whose shell may
 * use it.
 *
 * A file is there from the first time it is opened to write, and a folder from the first file that is named in it.
 */
internal class MediaDocuments(context: Context, user: UserId) : UserDocuments {
    private val resolver = ExternalResolver(ShellContext(context), user.value)
    private val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val root = "/storage/emulated/${user.value}"

    private class Row(val uri: Uri, val path: String, val document: UserDocument)

    override fun find(id: String): UserDocument? {
        // Without a provider nothing would be there, and that is no answer.
        resolver.requireReachable()
        return if (id == ROOT) UserDocument("", isFolder = true, 0, 0) else row(pathOf(id))?.document
    }

    override fun inside(id: String): List<UserDocument> {
        val path = pathOf(id)
        // By the path, since a moved file's row goes on naming the folder that it came from.
        val isDeeper = "${path.replace(SPECIAL, "!$0")}/%/%"
        return below(path, " AND ${MediaColumns.DATA} NOT LIKE ? ESCAPE '!'", isDeeper)
            .filter { it.path.length > path.length && '/' !in it.path.substring(path.length + 1) }
            .map { it.document }
    }

    override fun make(folder: String, name: String, isFolder: Boolean): String {
        if (!isFolder) {
            val uri = insert(folder, name)
            resolver.openFileDescriptor(uri, "w")?.close()
            return idOf(row(uri))
        }
        val id = "$folder${if (folder == ROOT) "" else "/"}$name"
        val _ = resolver.delete(insert(id, "kirizuku-${UUID.randomUUID()}"), null, null)
        return idOf(row(pathOf(id)))
    }

    private fun insert(folder: String, name: String): Uri {
        val values = placing(folder, name).apply { put(MediaColumns.MIME_TYPE, typeOf(name)) }
        return resolver.insert(files, values) ?: throw IOException("$name was not made")
    }

    override fun rename(id: String, folder: String, name: String): String {
        val path = pathOf(id)
        val old = row(path) ?: throw IOException("there is no such file")
        val values = placing(folder, name)
        // Of another type, the provider would add an ending to the name.
        if (!old.document.isFolder) values.put(MediaColumns.MIME_TYPE, typeOf(name))
        val _ = resolver.update(old.uri, values, WITH_HIDDEN)
        val renamed = row(old.uri)
        if (renamed == null || renamed.path == path) throw IOException("it was not renamed to $name")
        // What was in the folder has new rows, and the old ones stay.
        if (old.document.isFolder)
            below(path).forEach {
                val _ = resolver.delete(it.uri, WITH_HIDDEN)
            }
        return idOf(renamed)
    }

    override fun delete(id: String, recursive: Boolean) {
        val path = pathOf(id)
        val row = row(path) ?: throw IOException("there is no such file")
        if (recursive && row.document.isFolder) {
            // A folder only goes when it is empty.
            below(path)
                .sortedByDescending { it.path.length }
                .forEach {
                    val _ = resolver.delete(it.uri, WITH_HIDDEN)
                }
        }
        val _ = resolver.delete(row.uri, WITH_HIDDEN)
        // The row goes even when the file stays, and then it comes back.
        val _ = resolver.call(files, "scan_file", path, null)
        if (row(path) != null) throw IOException("not all of ${row.document.name} was deleted")
    }

    override fun open(id: String, mode: String): ParcelFileDescriptor {
        val row = row(pathOf(id)) ?: throw IOException("there is no such file")
        return resolver.openFileDescriptor(row.uri, mode) ?: throw IOException("it cannot be opened")
    }

    private fun placing(folder: String, name: String) =
        ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.RELATIVE_PATH, folder.removePrefix(ROOT) + "/")
        }

    private fun pathOf(id: String): String = if (id == ROOT) root else "$root/${id.removePrefix(ROOT)}"

    private fun idOf(row: Row?): String =
        ROOT + (row ?: throw IOException("it was not made")).path.removePrefix(root).removePrefix("/")

    private fun row(path: String): Row? = rows("${MediaColumns.DATA} = ?", listOf(path)).firstOrNull()

    private fun row(uri: Uri): Row? = rows("${MediaColumns._ID} = ?", listOfNotNull(uri.lastPathSegment)).firstOrNull()

    /** All that lies in the folder at [path], however deep: '0' is the character after '/'. */
    private fun below(path: String, more: String = "", value: String? = null): List<Row> =
        rows("${MediaColumns.DATA} >= ? AND ${MediaColumns.DATA} < ?$more", listOfNotNull("$path/", "${path}0", value))

    private fun rows(where: String, values: List<String>): List<Row> =
        resolver.query(files, COLUMNS, which(where, values), null)?.use { rows ->
            generateSequence { rows.takeIf { it.moveToNext() } }
                .map {
                    val path = it.getString(1)
                    val isFolder = it.getInt(2) == FORMAT_FOLDER
                    val modified = it.getLong(4) * MS_PER_SECOND
                    val name = path.substringAfterLast('/')
                    val document = UserDocument(name, isFolder, it.getLong(3), modified, it.getInt(5) == 1)
                    Row(Uri.withAppendedPath(files, it.getString(0)), path, document)
                }
                .toList()
        } ?: throw IOException("the files cannot be read")

    private fun which(where: String, values: List<String>) =
        Bundle(WITH_HIDDEN).apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values.toTypedArray())
        }

    private companion object {
        const val ROOT = "primary:"

        /** A folder is not empty while it holds a file in the bin, or one that its app has not finished. */
        val WITH_HIDDEN =
            Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }

        /** What `LIKE` does not take for itself. */
        val SPECIAL = Regex("[!%_]")

        val COLUMNS =
            arrayOf(
                MediaColumns._ID,
                MediaColumns.DATA,
                FORMAT,
                MediaColumns.SIZE,
                MediaColumns.DATE_MODIFIED,
                MediaColumns.IS_PENDING,
            )

        fun typeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: ANY_TYPE
    }
}

/** A provider checks that the package belongs to the caller, and this process is the shell's. */
private class ShellContext(context: Context) : ContextWrapper(context) {
    override fun getPackageName(): String = SHELL_PACKAGE

    override fun getOpPackageName(): String = SHELL_PACKAGE

    override fun getAttributionTag(): String? = null

    @RequiresApi(Build.VERSION_CODES.S)
    override fun getAttributionSource(): AttributionSource =
        AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PACKAGE).build()
}

/**
 * Gets providers as the `content` command does, since the activity manager knows no app in this process. The functions
 * that do it are abstract in the system's class and hidden from the SDK's, so nothing here says that they override.
 */
@Keep
@SuppressLint("PrivateApi") // Nothing is held back from a process that app_process started.
@Suppress("unused", "UNUSED_PARAMETER")
internal class ExternalResolver(context: Context, private val userId: Int) : ContentResolver(context) {
    private val token: IBinder = Binder()

    @Throws(IOException::class)
    fun requireReachable() {
        val provider =
            acquire() ?: throw IOException("the storage of user $userId cannot be reached, as when it is paused")
        val _ = releaseProvider(provider)
    }

    private fun acquire(): IContentProvider? =
        ActivityManagerApis.getContentProviderExternal(MediaStore.AUTHORITY, userId, token, "kirizuku")

    fun acquireProvider(context: Context?, name: String?): IContentProvider? = acquire()

    fun acquireUnstableProvider(context: Context?, name: String?): IContentProvider? = acquire()

    fun releaseProvider(provider: IContentProvider?): Boolean {
        // The one that takes no user releases the caller's own user's provider.
        val manager = Class.forName("android.app.IActivityManager\$Stub")
        val service =
            manager
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, ServiceManager.getService(Context.ACTIVITY_SERVICE))
        manager
            .getMethod(
                "removeContentProviderExternalAsUser",
                String::class.java,
                IBinder::class.java,
                Int::class.javaPrimitiveType,
            )
            .invoke(service, MediaStore.AUTHORITY, token, userId)
        return true
    }

    fun releaseUnstableProvider(provider: IContentProvider?): Boolean = releaseProvider(provider)

    fun unstableProviderDied(provider: IContentProvider?) = Unit
}
