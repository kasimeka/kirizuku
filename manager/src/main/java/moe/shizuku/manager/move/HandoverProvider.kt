package moe.shizuku.manager.move

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.UpdateEvent
import moe.shizuku.manager.settings.AppBackup
import moe.shizuku.manager.settings.hasSameSigner
import moe.shizuku.manager.storage.Destination

/** The whole backup as a stream, written as it is read: no copy of the pairing key is left anywhere. */
class HandoverProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = requireNotNull(context)
        val reader = callingPackage
        if (mode != "r" || reader == null || !context.hasSameSigner(reader)) {
            throw FileNotFoundException("only for an app with the same signature")
        }
        return openPipeHelper(uri, AppBackup.MIME_TYPE, null, null) { pipe, _, _, _, _ ->
            try {
                FileOutputStream(pipe.fileDescriptor).use { AppBackup.write(context, it, Destination.SAME_SIGNER) }
            } catch (e: IOException) {
                // The reader sees a backup without its end, and refuses it.
                Log.event(UpdateEvent(HANDOVER_FAILED, error = ErrorClass.of(e)))
            }
        }
    }

    override fun getType(uri: Uri): String = AppBackup.MIME_TYPE

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    companion object {
        fun uri(context: Context): Uri =
            Uri.Builder().scheme("content").authority("${context.packageName}.handover").path("backup").build()
    }
}
