package moe.shizuku.manager.ext.screenshot

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import moe.shizuku.manager.authorization.serverTransact
import moe.shizuku.manager.utils.newShellProcess
import rikka.shizuku.server.ServerConstants

/** [png] is still being made while it is read, and has to be closed. */
internal class Screenshot(val name: String, val size: PngSize, val png: InputStream, val hasProtected: Boolean?)

/** What protected windows look like in a screenshot. */
internal enum class ProtectedWindows {
    BLACK,

    /** Only a server that runs as root can. */
    SHOWN,
}

/** A picture that is still being made; [hasProtected] is null when nobody looked. */
private class Capturing(val png: InputStream, val hasProtected: Boolean?, val end: () -> Unit)

internal object Screenshots {
    private const val TIMEOUT_S = 10L
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSS", Locale.ROOT)

    /**
     * Captures the screen, with neither the light nor the sound in the picture. Blocks until it is captured.
     *
     * Every screenshot lights the screen up, and none is taken without: the user is to know of each one.
     */
    @Throws(IOException::class)
    fun take(context: Context, hasSound: Boolean, protectedWindows: ProtectedWindows): Screenshot {
        val light = LightFlash.prepare(context)
        var isTaken = false
        try {
            if (!light.isInPictures) light.play()
            val shot = capture(protectedWindows, onClosed = light::close)
            isTaken = true
            if (light.isInPictures) light.play()
            light.onCaptured()
            if (hasSound) ShutterSound.play(context)
            return shot
        } finally {
            if (!isTaken) light.close()
        }
    }

    private fun capture(protectedWindows: ProtectedWindows, onClosed: () -> Unit): Screenshot {
        val name = "Screenshot_${STAMP.format(LocalDateTime.now())}.png"
        val capturing =
            when (protectedWindows) {
                ProtectedWindows.BLACK -> fromScreencap()
                ProtectedWindows.SHOWN -> inTime(::fromServer)
            }
        val done = CountDownLatch(1)
        thread(name = "screenshot-timeout", isDaemon = true) {
            val _ = done.await(TIMEOUT_S, TimeUnit.SECONDS)
            val _ = runCatching { capturing.end() }
        }
        var isTaken = false
        try {
            val head = ByteArray(Png.HEAD_BYTES)
            // The screen is read before anything is written, and the picture then takes longer to compress.
            DataInputStream(capturing.png).readFully(head)
            val size = Png.size(head) ?: throw IOException("Android gave no picture")
            val png =
                WholePng(head, capturing.png) {
                    done.countDown()
                    onClosed()
                }
            isTaken = true
            return Screenshot(name, size, png, capturing.hasProtected)
        } finally {
            if (!isTaken) done.countDown()
        }
    }

    private fun fromScreencap(): Capturing {
        val process = newShellProcess("exec screencap -p 2>/dev/null") ?: throw IOException("screencap did not start")
        return Capturing(process.inputStream, hasProtected = null, end = process::destroy)
    }

    /** The server waits for Android, which nothing can call off: a late answer is closed unread. */
    private fun inTime(capture: () -> Capturing): Capturing {
        val answer = CompletableFuture<Capturing>()
        thread(name = "screenshot-server", isDaemon = true) {
            runCatching(capture)
                .onSuccess { if (!answer.complete(it)) it.end() }
                .onFailure { answer.completeExceptionally(it) }
        }
        return try {
            answer.get(TIMEOUT_S, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            // Whichever completes it first owns what was captured.
            if (answer.cancel(false)) throw IOException("Android took too long", e)
            runCatching { answer.join() }.getOrElse { throw IOException(it.cause?.message, it) }
        } catch (e: ExecutionException) {
            throw IOException(e.cause?.message, e)
        }
    }

    private fun fromServer(): Capturing {
        val (hasProtected, pipe) =
            try {
                serverTransact(ServerConstants.BINDER_TRANSACTION_SECURE_CAPTURE, {}) { reply ->
                    (reply.readInt() == 1) to ParcelFileDescriptor.CREATOR.createFromParcel(reply)
                }
            } catch (e: IllegalStateException) {
                throw IOException(e.message, e)
            } catch (e: RemoteException) {
                throw IOException("Shizuku stopped", e)
            }
        val png = ParcelFileDescriptor.AutoCloseInputStream(pipe)
        return Capturing(png, hasProtected, end = png::close)
    }
}
