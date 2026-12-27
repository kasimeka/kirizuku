package moe.shizuku.manager.ext.screenshot

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.manager.utils.newShellProcess

/** [png] is still being made while it is read, and has to be closed. */
internal class Screenshot(val name: String, val size: PngSize, val png: InputStream)

internal object Screenshots {
    private const val TIMEOUT_S = 10L
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSS", Locale.ROOT)

    /**
     * Captures the screen, with neither the light nor the sound in the picture. Blocks until it is captured.
     *
     * Every screenshot lights the screen up, and none is taken without: the user is to know of each one.
     */
    @Throws(IOException::class)
    fun take(context: Context, hasSound: Boolean): Screenshot {
        val light = LightFlash.prepare(context)
        var isTaken = false
        try {
            if (!light.isInPictures) light.play()
            val shot = capture(onClosed = light::close)
            isTaken = true
            if (light.isInPictures) light.play()
            light.onCaptured()
            if (hasSound) ShutterSound.play(context)
            return shot
        } finally {
            if (!isTaken) light.close()
        }
    }

    private fun capture(onClosed: () -> Unit): Screenshot {
        val name = "Screenshot_${STAMP.format(LocalDateTime.now())}.png"
        val process = newShellProcess("exec screencap -p 2>/dev/null") ?: throw IOException("screencap did not start")
        val done = CountDownLatch(1)
        thread(name = "screenshot-timeout", isDaemon = true) {
            val _ = done.await(TIMEOUT_S, TimeUnit.SECONDS)
            val _ = runCatching { process.destroy() }
        }
        var isTaken = false
        try {
            val head = ByteArray(Png.HEAD_BYTES)
            // screencap reads the screen before it writes anything, and then takes longer to compress it.
            DataInputStream(process.inputStream).readFully(head)
            val size = Png.size(head) ?: throw IOException("screencap gave no picture")
            val png =
                WholePng(head, process.inputStream) {
                    done.countDown()
                    onClosed()
                }
            isTaken = true
            return Screenshot(name, size, png)
        } finally {
            if (!isTaken) done.countDown()
        }
    }
}
