package moe.shizuku.manager.files

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something to draw a picture of. */
sealed interface PictureSource {
    data class OfFile(val thumbnail: FileThumbnail) : PictureSource

    /** An image that the extension has only the address of. */
    data class At(val uri: String) : PictureSource
}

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
        object : LruCache<PictureSource, Result>(CACHE_BYTES_MAX) {
            override fun sizeOf(key: PictureSource, value: Result): Int =
                when (value) {
                    is Result.Picture -> value.bitmap.width * value.bitmap.height * Int.SIZE_BYTES
                    Result.None -> NONE_BYTES
                }
        }

    fun known(source: PictureSource): Result? = cache[source]

    suspend fun load(resolver: ContentResolver, source: PictureSource): Result =
        known(source) ?: withContext(reads) { resultOf { small(resolver, source) }.also { cache.put(source, it) } }

    /** An image as large as a screen can use, or the small picture of anything else. */
    suspend fun loadLarge(resolver: ContentResolver, source: PictureSource): Result =
        withContext(reads) {
            resultOf {
                when (source) {
                    is PictureSource.At -> large(imageAt(resolver, source))
                    is PictureSource.OfFile ->
                        if (source.thumbnail.source == FileThumbnail.Source.IMAGE) large(imageIn(source.thumbnail))
                        else small(resolver, source)
                }
            }
        }

    /** Every decoder has failures of its own for a broken file, which then has no picture. */
    private fun resultOf(read: () -> Bitmap?): Result =
        runCatching(read).getOrNull()?.let { Result.Picture(it.asImageBitmap()) } ?: Result.None

    private fun small(resolver: ContentResolver, source: PictureSource): Bitmap? =
        when (source) {
            is PictureSource.At -> decode(imageAt(resolver, source))
            is PictureSource.OfFile -> read(source.thumbnail)
        }

    private fun imageAt(resolver: ContentResolver, source: PictureSource.At): ImageDecoder.Source =
        ImageDecoder.createSource(resolver, source.uri.toUri())

    private fun imageIn(thumbnail: FileThumbnail): ImageDecoder.Source = ImageDecoder.createSource {
        AssetFileDescriptor(FilesBackend.openRead(thumbnail.path), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    private fun large(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetSampleSize(FileThumbnail.sampleSizeWithin(info.size.width, info.size.height))
        }

    private fun read(thumbnail: FileThumbnail): Bitmap? =
        when (thumbnail.source) {
            FileThumbnail.Source.IMAGE -> decode(imageIn(thumbnail))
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
