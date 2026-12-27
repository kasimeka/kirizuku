package moe.shizuku.manager.ext.screenshot

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.WindowManager
import java.io.Closeable
import java.io.IOException
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.serverTransact
import rikka.shizuku.server.ServerConstants

private const val SWEEP_MS = 100L
private const val FRAME_MS = 8L
private const val NS_PER_MS = 1_000_000L
private const val BAND_SHARE = 3
private const val BAND_COLOR = 0x4DFFFFFF
private const val NAME_COLOR = 0xE6FFFFFF.toInt()
private const val NAME_SHADOW_COLOR = 0x80000000.toInt()
private const val NAME_WIDTH_SHARE = 0.6f
private const val NAME_HEIGHT_SHARE = 0.25f

/** The top of a band that enters above the screen and leaves below it; null once it is gone. */
internal fun bandTopPx(elapsedMs: Long, screenPx: Int, bandPx: Int): Float? =
    if (elapsedMs in 0..SWEEP_MS) elapsedMs.toFloat() / SWEEP_MS * (screenPx + bandPx) - bandPx else null

/** A band of light with the app's name on it, down the screen once. */
internal class LightSweep
private constructor(
    private val layer: SurfaceControl,
    private val surface: Surface,
    private val screenPx: Int,
    private val bandPx: Int,
    /** A screenshot taken while it plays would show it. */
    val isInPictures: Boolean,
) : Closeable {
    private var player: Thread? = null

    fun play() {
        check(player == null) { "a sweep plays once" }
        player = thread(name = "light-sweep") { sweep() }
    }

    /** One that plays goes on to its end. */
    override fun close() {
        if (player == null) release()
    }

    private fun sweep() {
        try {
            SurfaceControl.Transaction().use { transaction ->
                transaction.setVisibility(layer, true)
                val startNs = System.nanoTime()
                while (true) {
                    val topPx = bandTopPx((System.nanoTime() - startNs) / NS_PER_MS, screenPx, bandPx) ?: break
                    transaction.moveTo(layer, topPx).apply()
                    Thread.sleep(FRAME_MS)
                }
            }
        } finally {
            release()
        }
    }

    private fun release() {
        SurfaceControl.Transaction().use { it.reparent(layer, null).apply() }
        surface.release()
        layer.release()
    }

    companion object {
        /** Null when the light cannot be shown: a screenshot does without it. */
        fun prepare(context: Context): LightSweep? = runCatching { create(context) }.getOrNull()

        private fun create(context: Context): LightSweep {
            val screen = screenBounds(context)
            val bandPx = (screen.height() / BAND_SHARE).coerceAtLeast(1)
            return serverTransact(
                ServerConstants.BINDER_TRANSACTION_CREATE_LIGHT_LAYER,
                {
                    writeInt(screen.width())
                    writeInt(bandPx)
                },
            ) { reply ->
                // A server from before an update of the app does not know the call.
                if (reply.dataAvail() == 0) throw IOException("the server has no light")
                val isInPictures = reply.readInt() != 0
                val layer = SurfaceControl.CREATOR.createFromParcel(reply)
                val surface = Surface(layer)
                draw(surface, context.getString(R.string.app_name), screen.width(), bandPx)
                LightSweep(layer, surface, screen.height(), bandPx, isInPictures)
            }
        }

        private fun screenBounds(context: Context): Rect {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            return context
                .createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                .getSystemService(WindowManager::class.java)
                .maximumWindowMetrics
                .bounds
        }

        private fun draw(surface: Surface, name: String, widthPx: Int, bandPx: Int) {
            val canvas = surface.lockHardwareCanvas() ?: throw IOException("the layer has no canvas")
            try {
                canvas.drawBand(name, widthPx.toFloat(), bandPx.toFloat())
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
        }

        private fun Canvas.drawBand(name: String, widthPx: Float, heightPx: Float) {
            val colors = intArrayOf(Color.TRANSPARENT, BAND_COLOR, Color.TRANSPARENT)
            val light =
                Paint().apply { shader = LinearGradient(0f, 0f, 0f, heightPx, colors, null, Shader.TileMode.CLAMP) }
            drawRect(0f, 0f, widthPx, heightPx, light)

            val text =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = NAME_COLOR
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                    textSize = heightPx * NAME_HEIGHT_SHARE
                    textSize *= (widthPx * NAME_WIDTH_SHARE / measureText(name)).coerceAtMost(1f)
                    // Without it the name is lost on a white screen.
                    setShadowLayer(textSize / 8, 0f, 0f, NAME_SHADOW_COLOR)
                }
            drawText(name, widthPx / 2, (heightPx - text.ascent() - text.descent()) / 2, text)
        }
    }
}

@SuppressLint("NewApi") // Public since Android 13, and there before it: HiddenApiExemption.kt opens it.
internal fun SurfaceControl.Transaction.moveTo(layer: SurfaceControl, topPx: Float): SurfaceControl.Transaction =
    setPosition(layer, 0f, topPx)
