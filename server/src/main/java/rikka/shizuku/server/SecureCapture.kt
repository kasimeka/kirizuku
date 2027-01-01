package rikka.shizuku.server

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.view.SurfaceControl
import java.io.IOException
import java.lang.reflect.Method
import kotlin.concurrent.thread

/**
 * A picture of the main display that shows protected windows too, which Android lets root alone take. What a video
 * keeps under hardware protection stays black.
 */
internal class SecureCapture private constructor(private val picture: Bitmap, private val hasProtected: Boolean) {
    /** Hands over whether a protected window is in the picture, and a pipe that its PNG is being written into. */
    @Throws(IOException::class)
    fun writeTo(reply: Parcel) {
        val (source, sink) = ParcelFileDescriptor.createPipe()
        reply.writeInt(if (hasProtected) 1 else 0)
        source.writeToParcel(reply, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
        thread(name = "secure-capture", isDaemon = true) {
            // Whoever reads may leave early; what it has then does not end as a PNG does.
            val _ = runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(sink).use { out ->
                    val _ = picture.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
                }
            }
            picture.recycle()
        }
    }

    @SuppressLint("PrivateApi", "BlockedPrivateApi") // The server runs outside an app's hidden API policy.
    companion object {
        private const val PNG_QUALITY = 100
        private const val SECURE_CONTENT_CAPTURE = 1

        /** Blocks until the screen is read. Throws when this Android has no such call or refuses it. */
        fun take(): SecureCapture {
            val owner = captureOwner()
            val args = displayArgs(owner)
            val shot =
                checkNotNull(owner.getMethod("captureDisplay", args.javaClass).invoke(null, args)) {
                    "Android gave no picture"
                }
            val onGpu = checkNotNull(shot.call("asBitmap") as Bitmap?) { "Android gave a picture without pixels" }
            val picture = checkNotNull(onGpu.copy(Bitmap.Config.ARGB_8888, false)) { "the picture was not copied" }
            onGpu.recycle()
            return SecureCapture(picture, hasProtected = shot.call("containsSecureLayers") == true)
        }

        /** The class with Android's capture call, which moved in Android 14 and again in Android 17. */
        private fun captureOwner(): Class<*> =
            listOf("android.window.ScreenCaptureInternal", "android.window.ScreenCapture").firstNotNullOfOrNull { name
                ->
                classOrNull(name)?.takeIf { it.hasMethod("captureDisplay") }
            } ?: SurfaceControl::class.java

        private fun displayArgs(owner: Class<*>): Any {
            val builder =
                Class.forName("${owner.name}\$DisplayCaptureArgs\$Builder")
                    .getConstructor(IBinder::class.java)
                    .newInstance(mainDisplay())
            val setters = builder.javaClass.methods
            val byPolicy = setters.firstOrNull { it.name == "setSecureContentPolicy" }
            val _ =
                if (byPolicy != null) {
                    byPolicy.invoke(builder, SECURE_CONTENT_CAPTURE)
                } else {
                    setters.first { it.name == "setCaptureSecureLayers" }.invoke(builder, true)
                }
            // Each parent class has a build() of its own type too.
            return checkNotNull(setters.first { it.name == "build" && !it.isBridge }.invoke(builder))
        }

        private fun mainDisplay(): IBinder {
            val owner = displayOwner()
            val ids = owner.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray?
            val main = checkNotNull(ids?.firstOrNull()) { "no display" }
            val token = owner.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, main)
            return checkNotNull(token as IBinder?) { "no token for the display" }
        }

        /** The class that knows the displays. Android 14 moved it into the system server's own code. */
        private fun displayOwner(): Class<*> =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) SurfaceControl::class.java
            else systemServerDisplays

        private val systemServerDisplays: Class<*> by lazy {
            val loader =
                Class.forName("com.android.internal.os.ClassLoaderFactory")
                    .getDeclaredMethod(
                        "createClassLoader",
                        String::class.java,
                        String::class.java,
                        String::class.java,
                        ClassLoader::class.java,
                        Int::class.javaPrimitiveType,
                        Boolean::class.javaPrimitiveType,
                        String::class.java,
                    )
                    .invoke(null, SYSTEM_SERVER, null, null, ClassLoader.getSystemClassLoader(), 0, true, null)
            val displays = (loader as ClassLoader).loadClass("com.android.server.display.DisplayControl")
            // Its native half is registered by the library that the system server loads.
            val load: Method =
                Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
            load.isAccessible = true
            val _ = load.invoke(Runtime.getRuntime(), displays, "android_servers")
            displays
        }

        private const val SYSTEM_SERVER = "/system/framework/services.jar"

        private fun classOrNull(name: String): Class<*>? =
            try {
                Class.forName(name)
            } catch (_: ClassNotFoundException) {
                null
            }

        private fun Class<*>.hasMethod(name: String): Boolean = methods.any { it.name == name }

        private fun Any.call(name: String): Any? = javaClass.getMethod(name).invoke(this)
    }
}
