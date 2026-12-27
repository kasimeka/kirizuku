package moe.shizuku.manager.ext.screenshot

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.manager.utils.newShellProcess

internal data class Screenshot(
    val uri: Uri,
    val path: String,
    val name: String,
    val size: PngSize,
    val sizeBytes: Long,
)

/** What tells the user, besides a notification, that a screenshot was taken. */
internal data class ScreenshotCues(val sound: Boolean, val flash: Boolean)

internal object Screenshots {
    private const val TIMEOUT_S = 10L
    private val FOLDER = "${Environment.DIRECTORY_DCIM}/${Environment.DIRECTORY_SCREENSHOTS}"
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSS", Locale.ROOT)

    /** Takes one and saves it. The cues come once the screen is read, so none is in the picture. Blocking. */
    @Throws(IOException::class)
    fun take(context: Context, cues: ScreenshotCues): Screenshot {
        val sweep = if (cues.flash) LightSweep.prepare(context.applicationInfo.sourceDir) else null
        return sweep.use {
            take(context) { size ->
                sweep?.play(size)
                if (cues.sound) ShutterSound.play(context)
            }
        }
    }

    private fun take(context: Context, onCaptured: (PngSize) -> Unit): Screenshot {
        val name = "Screenshot_${STAMP.format(LocalDateTime.now())}.png"
        val process = newShellProcess("exec screencap -p 2>/dev/null") ?: throw IOException("screencap did not start")
        val done = CountDownLatch(1)
        thread(name = "screenshot-timeout", isDaemon = true) {
            val _ = done.await(TIMEOUT_S, TimeUnit.SECONDS)
            val _ = runCatching { process.destroy() }
        }
        return try {
            save(context, name, process.inputStream, onCaptured)
        } finally {
            done.countDown()
        }
    }

    private fun save(context: Context, name: String, png: InputStream, onCaptured: (PngSize) -> Unit): Screenshot {
        val head = ByteArray(Png.HEAD_BYTES)
        DataInputStream(png).readFully(head)
        val size = Png.size(head) ?: throw IOException("screencap gave no picture")
        // screencap reads the screen before it writes anything, and then takes longer to compress it.
        onCaptured(size)

        val resolver = context.contentResolver
        val row =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        val uri =
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row)
                ?: throw IOException("the gallery took no new picture")
        var isSaved = false
        try {
            val bytes =
                (resolver.openOutputStream(uri) ?: throw IOException("the new picture did not open")).use { out ->
                    out.write(head)
                    head.size + copyToEnd(png, out)
                }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val path =
                resolver.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            isSaved = true
            return Screenshot(
                uri = uri,
                path = path ?: "${Environment.getExternalStorageDirectory()}/$FOLDER/$name",
                name = name,
                size = size,
                sizeBytes = bytes,
            )
        } finally {
            if (!isSaved) resolver.delete(uri, null, null)
        }
    }
}

private const val PICTURE_BYTES_MAX = 128L * 1024 * 1024
private const val COPY_BYTES = 64 * 1024

/** Copies a PNG up to its last chunk; one that stops before it was cut off. How many bytes there were. */
@Throws(IOException::class)
internal fun copyToEnd(png: InputStream, out: OutputStream, bytesMax: Long = PICTURE_BYTES_MAX): Long {
    val buffer = ByteArray(COPY_BYTES)
    var tail = ByteArray(0)
    var total = 0L
    while (true) {
        val count = png.read(buffer)
        if (count < 0) break
        total += count
        if (total > bytesMax) throw IOException("the picture is larger than $bytesMax bytes")
        out.write(buffer, 0, count)
        val from = (count - Png.END_BYTES).coerceAtLeast(0)
        tail =
            (tail + buffer.copyOfRange(from, count)).let {
                it.copyOfRange((it.size - Png.END_BYTES).coerceAtLeast(0), it.size)
            }
    }
    if (!Png.isEnd(tail)) throw IOException("the picture was cut off after $total bytes")
    return total
}
