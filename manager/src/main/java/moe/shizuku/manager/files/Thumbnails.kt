package moe.shizuku.manager.files

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The small pictures of files, a few read at a time and the last ones kept. */
object Thumbnails {
    /** What a file turned out to have. */
    sealed interface Result {
        data class Picture(val bitmap: ImageBitmap) : Result

        /** Kept too, so that a broken file is not read again each time its row comes back. */
        data object None : Result
    }

    private const val SIDE_PX = 144
    private const val CACHE_BYTES_MAX = 16 * 1024 * 1024
    private const val NONE_BYTES = 256
    private const val READS_AT_ONCE = 4

    private val reads = Dispatchers.IO.limitedParallelism(READS_AT_ONCE)

    private val cache =
        object : LruCache<FileThumbnail, Result>(CACHE_BYTES_MAX) {
            override fun sizeOf(key: FileThumbnail, value: Result): Int =
                when (value) {
                    is Result.Picture -> value.bitmap.width * value.bitmap.height * Int.SIZE_BYTES
                    Result.None -> NONE_BYTES
                }
        }

    fun known(thumbnail: FileThumbnail): Result? = cache[thumbnail]

    suspend fun load(thumbnail: FileThumbnail): Result =
        known(thumbnail)
            ?: withContext(reads) {
                // Every decoder has failures of its own for a broken file, and the row then keeps its icon.
                val bitmap = runCatching { read(thumbnail) }.getOrNull()
                val result = if (bitmap == null) Result.None else Result.Picture(bitmap.asImageBitmap())
                cache.put(thumbnail, result)
                result
            }

    private fun read(thumbnail: FileThumbnail): Bitmap? =
        when (thumbnail.source) {
            FileThumbnail.Source.IMAGE ->
                decode(
                    ImageDecoder.createSource {
                        AssetFileDescriptor(
                            FilesBackend.openRead(thumbnail.path),
                            0,
                            AssetFileDescriptor.UNKNOWN_LENGTH,
                        )
                    }
                )
            FileThumbnail.Source.VIDEO ->
                fromMedia(thumbnail) {
                    getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIDE_PX * 2, SIDE_PX * 2)
                }
            FileThumbnail.Source.COVER ->
                fromMedia(thumbnail) {
                    embeddedPicture?.let { decode(ImageDecoder.createSource(ByteBuffer.wrap(it))) }
                }
            FileThumbnail.Source.APP -> FilesBackend.openRead(thumbnail.path).use { packageIcon(it, SIDE_PX) }
        }

    private fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetSampleSize(FileThumbnail.sampleSize(info.size.width, info.size.height, SIDE_PX))
        }

    private fun fromMedia(thumbnail: FileThumbnail, picture: MediaMetadataRetriever.() -> Bitmap?): Bitmap? =
        FilesBackend.openRead(thumbnail.path).use { file ->
            MediaMetadataRetriever().use { media ->
                media.setDataSource(file.fileDescriptor)
                media.picture()
            }
        }
}
