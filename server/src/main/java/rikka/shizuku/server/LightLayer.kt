package rikka.shizuku.server

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.os.Parcel
import android.os.Parcelable
import android.view.SurfaceControl

/**
 * A layer above everything on the main display, which the shell user may add with no permission to draw over apps. It
 * is still empty and hidden: whoever gets it draws, shows, moves and removes it.
 *
 * What is set here reaches the display in no fixed order with what its owner sets, so the two set different things:
 * visibility is only the owner's to change.
 */
internal class LightLayer private constructor(private val layer: SurfaceControl, private val isInPictures: Boolean) {
    /** Hands the layer over: it goes away with the last process that holds it. */
    fun writeTo(reply: Parcel) {
        reply.writeInt(if (isInPictures) 1 else 0)
        layer.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
    }

    @SuppressLint("PrivateApi", "BlockedPrivateApi") // The server runs outside an app's hidden API policy.
    companion object {
        /** Of two layers the one with the higher [order] is on top. */
        @SuppressLint("NewApi") // setHidden is public since Android 13, and there before it.
        fun create(widthPx: Int, heightPx: Int, order: Int): LightLayer {
            require(order in 0..ORDER_MAX) { "a layer at $order" }
            require(widthPx in 1..SIDE_PX_MAX) { "a layer $widthPx px wide" }
            require(heightPx in 1..SIDE_PX_MAX) { "a layer $heightPx px high" }
            val layer =
                SurfaceControl.Builder()
                    .setName("kiri-light")
                    .setBufferSize(widthPx, heightPx)
                    .setFormat(PixelFormat.RGBA_8888)
                    .setHidden(true)
                    .build()
            val isLeftOut =
                SurfaceControl.Transaction().use { transaction ->
                    transaction.onMainDisplay(layer).setLayer(layer, Int.MAX_VALUE - 1 - ORDER_MAX + order)
                    transaction.leaveOutOfPictures(layer).also { transaction.apply() }
                }
            return LightLayer(layer, isInPictures = !isLeftOut)
        }

        private fun SurfaceControl.Transaction.onMainDisplay(layer: SurfaceControl): SurfaceControl.Transaction =
            apply {
                val _ =
                    javaClass
                        .getMethod("setLayerStack", SurfaceControl::class.java, Int::class.javaPrimitiveType)
                        .invoke(this, layer, 0)
            }

        /** False on Android 11, which cannot. */
        private fun SurfaceControl.Transaction.leaveOutOfPictures(layer: SurfaceControl): Boolean =
            try {
                val _ =
                    javaClass
                        .getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
                        .invoke(this, layer, true)
                true
            } catch (_: NoSuchMethodException) {
                false
            }

        private const val SIDE_PX_MAX = 16_384
        private const val ORDER_MAX = 1
    }
}
