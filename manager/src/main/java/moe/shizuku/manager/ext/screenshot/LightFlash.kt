package moe.shizuku.manager.ext.screenshot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import android.view.WindowManager
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.serverTransact
import moe.shizuku.manager.ui.theme.primaryOnWhite
import rikka.shizuku.server.ServerConstants

private const val FLASH_MS = 100L
private const val SHOWN_MS_MAX = 300L
/** One colour looks the same at any size, so a few pixels of it are stretched over the screen. */
private const val LIGHT_SIDE_PX = 16

/** Where the name goes: the middle of the screen, a bit over half as wide as its narrow side. */
internal fun nameBounds(screenWidthPx: Int, screenHeightPx: Int): NameBounds {
    val widthPx = (minOf(screenWidthPx, screenHeightPx) * 3 / 5).coerceAtLeast(1)
    val heightPx = (widthPx / 4).coerceAtLeast(1)
    return NameBounds(
        leftPx = (screenWidthPx - widthPx) / 2,
        topPx = (screenHeightPx - heightPx) / 2,
        widthPx = widthPx,
        heightPx = heightPx,
    )
}

internal data class NameBounds(val leftPx: Int, val topPx: Int, val widthPx: Int, val heightPx: Int)

/** The whole screen turns white once, with the app's name in the middle. */
internal class LightFlash private constructor(private val layers: List<Layer>) : Closeable {
    private class Layer(val control: SurfaceControl, val bounds: Rect, val isInPictures: Boolean)

    private var player: Thread? = null

    /** A screenshot taken while it plays would show it. */
    val isInPictures: Boolean = layers.any { it.isInPictures }

    fun play() {
        check(player == null) { "a flash plays once" }
        player = thread(name = "light-flash") { flash() }
    }

    /** One that plays goes on to its end. */
    override fun close() {
        if (player == null) release()
    }

    private fun flash() {
        try {
            SurfaceControl.Transaction().use { transaction ->
                layers.forEach { transaction.place(it).setVisibility(it.control, true) }
                transaction.applyAndWait()
            }
            Thread.sleep(FLASH_MS)
        } finally {
            release()
        }
    }

    private fun release() {
        SurfaceControl.Transaction().use { transaction ->
            layers.forEach { transaction.reparent(it.control, null) }
            transaction.apply()
        }
        layers.forEach { it.control.release() }
    }

    @Suppress("DEPRECATION") // What replaces it is only there since Android 13.
    private fun SurfaceControl.Transaction.place(layer: Layer): SurfaceControl.Transaction =
        setGeometry(layer.control, null, layer.bounds, Surface.ROTATION_0)

    /** Returns once the display has taken the change, which it can be late to do while the screen is read. */
    private fun SurfaceControl.Transaction.applyAndWait() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val shown = CountDownLatch(1)
            addTransactionCommittedListener(Runnable::run) { shown.countDown() }.apply()
            val _ = shown.await(SHOWN_MS_MAX, TimeUnit.MILLISECONDS)
        } else {
            apply()
        }
    }

    companion object {
        /** Null when the light cannot be shown: a screenshot does without it. */
        fun prepare(context: Context): LightFlash? = runCatching { create(context) }.getOrNull()

        private fun create(context: Context): LightFlash {
            val screen = screenBounds(context)
            val light =
                layer(LIGHT_SIDE_PX, LIGHT_SIDE_PX, Rect(0, 0, screen.width(), screen.height())) {
                    drawColor(Color.WHITE, PorterDuff.Mode.SRC)
                }
            val at = nameBounds(screen.width(), screen.height())
            val bounds = Rect(at.leftPx, at.topPx, at.leftPx + at.widthPx, at.topPx + at.heightPx)
            // Of two layers of the same height the later one is on top.
            val name =
                layer(at.widthPx, at.heightPx, bounds) {
                    drawColor(Color.TRANSPARENT, PorterDuff.Mode.SRC)
                    drawName(context.getString(R.string.app_name), at, primaryOnWhite(context))
                }
            return LightFlash(listOf(light, name))
        }

        private fun layer(widthPx: Int, heightPx: Int, bounds: Rect, draw: Canvas.() -> Unit): Layer =
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_CREATE_LIGHT_LAYER,
                {
                    writeInt(widthPx)
                    writeInt(heightPx)
                },
            ) { reply ->
                // A server from before an update of the app does not know the call.
                if (reply.dataAvail() == 0) throw IOException("the server has no light")
                val isInPictures = reply.readInt() != 0
                val control = SurfaceControl.CREATOR.createFromParcel(reply)
                val surface = Surface(control)
                try {
                    // A hardware canvas would first have to start the renderer, at a cost in time and power.
                    val canvas = surface.lockCanvas(null) ?: throw IOException("the layer has no canvas")
                    canvas.draw()
                    surface.unlockCanvasAndPost(canvas)
                } finally {
                    surface.release()
                }
                Layer(control, bounds, isInPictures)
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

        private fun Canvas.drawName(name: String, at: NameBounds, nameColor: Int) {
            val text =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = nameColor
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                    textSize = at.heightPx / 2f
                    textSize *= (at.widthPx / measureText(name)).coerceAtMost(1f)
                }
            drawText(name, at.widthPx / 2f, (at.heightPx - text.ascent() - text.descent()) / 2, text)
        }
    }
}
