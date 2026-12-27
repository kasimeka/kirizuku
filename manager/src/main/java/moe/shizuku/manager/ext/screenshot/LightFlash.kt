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
import java.util.EnumSet
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.serverTransact
import moe.shizuku.manager.ui.theme.OverlayColors
import moe.shizuku.manager.ui.theme.overlayColors
import rikka.shizuku.server.ServerConstants

/** One colour looks the same at any size, so a few pixels of it are stretched over the screen. */
private const val LIGHT_SIDE_PX = 16
/** The rest is for the edge around the letters. */
private const val NAME_WIDTH_SHARE = 0.94f

/** Where the name goes: the middle of the screen, two thirds as wide as its narrow side. */
internal fun nameBounds(screenWidthPx: Int, screenHeightPx: Int): NameBounds {
    val widthPx = (minOf(screenWidthPx, screenHeightPx) * 2 / 3).coerceAtLeast(1)
    val heightPx = (widthPx / 3).coerceAtLeast(1)
    return NameBounds(
        leftPx = (screenWidthPx - widthPx) / 2,
        topPx = (screenHeightPx - heightPx) / 2,
        widthPx = widthPx,
        heightPx = heightPx,
    )
}

internal data class NameBounds(val leftPx: Int, val topPx: Int, val widthPx: Int, val heightPx: Int)

/**
 * Lights the whole screen up once, with the app's name in the middle, from [play] until the display has shown it and
 * the screen has been captured, whichever comes last.
 */
internal class LightFlash private constructor(private val layers: List<Layer>) : Closeable {
    /** [picture] is what was drawn, which [bounds] on the screen may be larger than. */
    private class Layer(
        val control: SurfaceControl,
        val picture: Rect,
        val bounds: Rect,
        val isInPictures: Boolean,
    )

    private enum class Awaited {
        SHOWN,
        CAPTURED,
    }

    private val awaited: MutableSet<Awaited> = EnumSet.allOf(Awaited::class.java)
    private var isGone = false

    /** A screenshot taken while it is on would show it. */
    val isInPictures: Boolean = layers.any { it.isInPictures }

    fun play() {
        SurfaceControl.Transaction().use { transaction ->
            layers.forEach { transaction.place(it).setVisibility(it.control, true) }
            transaction.applyThen { onDone(Awaited.SHOWN) }
        }
    }

    fun onCaptured() = onDone(Awaited.CAPTURED)

    @Synchronized
    private fun onDone(what: Awaited) {
        awaited -= what
        if (awaited.isEmpty()) close()
    }

    /** Also for a light that was never shown, as with the screen off. */
    @Synchronized
    override fun close() {
        if (isGone) return
        isGone = true
        SurfaceControl.Transaction().use { transaction ->
            layers.forEach { transaction.reparent(it.control, null) }
            transaction.apply()
        }
        layers.forEach { it.control.release() }
    }

    /** Without the size of the picture, Android does not stretch it. */
    @Suppress("DEPRECATION") // What replaces it is only there since Android 13.
    private fun SurfaceControl.Transaction.place(layer: Layer): SurfaceControl.Transaction =
        setGeometry(layer.control, layer.picture, layer.bounds, Surface.ROTATION_0)

    /** Android 15 tells when the display has shown a change, Android 13 when it was handed to the display. */
    private fun SurfaceControl.Transaction.applyThen(onShown: () -> Unit) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                addTransactionCompletedListener(Runnable::run) { onShown() }.apply()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                addTransactionCommittedListener(Runnable::run) { onShown() }.apply()
            else -> {
                apply()
                onShown()
            }
        }
    }

    companion object {
        @Throws(IOException::class)
        fun prepare(context: Context): LightFlash =
            runCatching { create(context) }
                .getOrElse { throw IOException("the screen cannot light up to show that a screenshot is taken", it) }

        private fun create(context: Context): LightFlash {
            val screen = screenBounds(context)
            val colors = overlayColors(context)
            val light =
                layer(order = 0, LIGHT_SIDE_PX, LIGHT_SIDE_PX, Rect(0, 0, screen.width(), screen.height())) {
                    drawColor(colors.veil, PorterDuff.Mode.SRC)
                }
            val at = nameBounds(screen.width(), screen.height())
            val bounds = Rect(at.leftPx, at.topPx, at.leftPx + at.widthPx, at.topPx + at.heightPx)
            val name =
                layer(order = 1, at.widthPx, at.heightPx, bounds) {
                    drawColor(Color.TRANSPARENT, PorterDuff.Mode.SRC)
                    drawName(context.getString(R.string.app_name), at, colors)
                }
            return LightFlash(listOf(light, name))
        }

        private fun layer(order: Int, widthPx: Int, heightPx: Int, bounds: Rect, draw: Canvas.() -> Unit): Layer =
            serverTransact(
                ServerConstants.BINDER_TRANSACTION_CREATE_LIGHT_LAYER,
                {
                    writeInt(widthPx)
                    writeInt(heightPx)
                    writeInt(order)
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
                Layer(control, Rect(0, 0, widthPx, heightPx), bounds, isInPictures)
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

        private fun Canvas.drawName(name: String, at: NameBounds, colors: OverlayColors) {
            val text =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                    textSize = at.heightPx.toFloat()
                    textSize *= (at.widthPx * NAME_WIDTH_SHARE / measureText(name)).coerceAtMost(1f)
                    strokeWidth = textSize / 8
                    strokeJoin = Paint.Join.ROUND
                }
            val baselinePx = (at.heightPx - text.ascent() - text.descent()) / 2
            // The edge keeps the name readable on a screen of its own colour.
            text.color = colors.textEdge
            text.style = Paint.Style.STROKE
            drawText(name, at.widthPx / 2f, baselinePx, text)
            text.color = colors.text
            text.style = Paint.Style.FILL
            drawText(name, at.widthPx / 2f, baselinePx, text)
        }
    }
}
