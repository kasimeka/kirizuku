package moe.shizuku.manager.ext.stored

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.io.InputStream

internal data class GalleryPicture(val uri: Uri, val path: String, val name: String, val sizeBytes: Long)

internal enum class GalleryKind(val collection: Uri) {
    PICTURE(MediaStore.Images.Media.EXTERNAL_CONTENT_URI),
    VIDEO(MediaStore.Video.Media.EXTERNAL_CONTENT_URI);

    companion object {
        fun of(mimeType: String): GalleryKind? =
            when (mimeType.substringBefore('/')) {
                "image" -> PICTURE
                "video" -> VIDEO
                else -> null
            }
    }
}

internal class Gallery(private val context: Context) {
    /** It is there whole or not at all. [folder] is below the shared storage. */
    @Throws(IOException::class)
    fun save(kind: GalleryKind, mimeType: String, folder: String, name: String, from: InputStream): GalleryPicture {
        val resolver = context.contentResolver
        val row =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = resolver.insert(kind.collection, row) ?: throw IOException("the gallery took no new picture")
        var isSaved = false
        try {
            val sizeBytes =
                (resolver.openOutputStream(uri) ?: throw IOException("the new picture did not open")).use {
                    copyAll(from, it)
                }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val path =
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            isSaved = true
            return GalleryPicture(
                uri = uri,
                path = path ?: "${Environment.getExternalStorageDirectory()}/$folder/$name",
                name = path?.substringAfterLast('/') ?: name,
                sizeBytes = sizeBytes,
            )
        } finally {
            if (!isSaved) resolver.delete(uri, null, null)
        }
    }
}
