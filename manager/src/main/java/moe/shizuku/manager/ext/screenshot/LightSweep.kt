package moe.shizuku.manager.ext.screenshot

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.Keep
import java.io.Closeable
import java.io.IOException
import kotlin.system.exitProcess
import moe.shizuku.manager.utils.newShellProcess
import moe.shizuku.manager.utils.shellQuote

private const val SWEEP_MS = 100L
private const val FRAME_MS = 8L
private const val BAND_SHARE = 3
private const val BAND_COLOR = 0x4DFFFFFF

/** The top of a band that enters above the screen and leaves below it; null once it is gone. */
internal fun bandTopPx(elapsedMs: Long, screenPx: Int, bandPx: Int): Float? =
    if (elapsedMs in 0..SWEEP_MS) elapsedMs.toFloat() / SWEEP_MS * (screenPx + bandPx) - bandPx else null

/**
 * A band of light down the screen, drawn by a process of the shell user: it may add a layer to the display itself, with
 * no permission to draw over apps and without pausing the one that is open. The process takes longer to start than the
 * sweep takes, so it starts before the screenshot and waits for [play].
 */
internal class LightSweep private constructor(private val process: Process) : Closeable {
    fun play(size: PngSize) {
        val _ = runCatching {
            process.outputStream.bufferedWriter().apply {
                write("${size.widthPx} ${size.heightPx}\n")
                flush()
            }
        }
    }

    /** Without a [play] before it, nothing is drawn. The process ends by itself. */
    override fun close() {
        val _ = runCatching { process.outputStream.close() }
    }

    companion object {
        fun prepare(apkPath: String): LightSweep? =
            newShellProcess(
                    "CLASSPATH=${shellQuote(apkPath)} exec app_process / ${LightSweepProcess::class.java.name} " +
                        ">/dev/null 2>&1"
                )
                ?.let(::LightSweep)
    }
}

/** What app_process runs, by name (proguard-rules.pro keeps it). */
@Keep
internal object LightSweepProcess {
    @JvmStatic
    fun main(@Suppress("UNUSED_PARAMETER") args: Array<String>) {
        val size = readlnOrNull()?.split(' ')?.mapNotNull { it.toIntOrNull()?.takeIf { px -> px > 0 } }
        if (size?.size == 2) sweep(PngSize(size[0], size[1]))
        // The renderer's threads would keep the process.
        exitProcess(0)
    }

    private fun sweep(screen: PngSize) {
        val bandPx = (screen.heightPx / BAND_SHARE).coerceAtLeast(1)
        val layer =
            SurfaceControl.Builder()
                .setName("kiri-light-sweep")
                .setBufferSize(screen.widthPx, bandPx)
                .setFormat(PixelFormat.RGBA_8888)
                .build()
        val surface = Surface(layer)
        val transaction = SurfaceControl.Transaction()
        try {
            draw(surface, screen.widthPx, bandPx)
            transaction.onMainDisplay(layer).setLayer(layer, Int.MAX_VALUE - 1).setVisibility(layer, true)
            val startNs = System.nanoTime()
            while (true) {
                val topPx = bandTopPx((System.nanoTime() - startNs) / NS_PER_MS, screen.heightPx, bandPx) ?: break
                transaction.moveTo(layer, topPx).apply()
                Thread.sleep(FRAME_MS)
            }
        } finally {
            transaction.reparent(layer, null).apply()
            surface.release()
            layer.release()
        }
    }

    private fun draw(surface: Surface, widthPx: Int, bandPx: Int) {
        val canvas = surface.lockHardwareCanvas() ?: throw IOException("the layer has no canvas")
        val colors = intArrayOf(Color.TRANSPARENT, BAND_COLOR, Color.TRANSPARENT)
        val light =
            Paint().apply { shader = LinearGradient(0f, 0f, 0f, bandPx.toFloat(), colors, null, Shader.TileMode.CLAMP) }
        canvas.drawRect(0f, 0f, widthPx.toFloat(), bandPx.toFloat(), light)
        surface.unlockCanvasAndPost(canvas)
    }

    @SuppressLint("PrivateApi", "BlockedPrivateApi") // app_process runs outside an app's hidden API policy.
    private fun SurfaceControl.Transaction.onMainDisplay(layer: SurfaceControl): SurfaceControl.Transaction = apply {
        val _ =
            javaClass
                .getMethod("setLayerStack", SurfaceControl::class.java, Int::class.javaPrimitiveType)
                .invoke(this, layer, 0)
    }

    @SuppressLint("NewApi") // Public since Android 13, and there before it: see onMainDisplay.
    private fun SurfaceControl.Transaction.moveTo(layer: SurfaceControl, topPx: Float): SurfaceControl.Transaction =
        setPosition(layer, 0f, topPx)

    private const val NS_PER_MS = 1_000_000L
}
