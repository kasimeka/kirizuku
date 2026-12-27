package moe.shizuku.manager.manage

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.os.Binder
import android.os.Parcel
import java.lang.reflect.Proxy
import moe.shizuku.manager.utils.HiddenApiExemption
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * An `IProcessObserver`, for a service that runs as the shell: [onChanged] gets the uid of an app whose process gained
 * or lost its foreground activities. The system takes any number of them.
 */
internal class ForegroundProcessObserver(private val onChanged: (uid: Int) -> Unit) {
    var isRegistered = false
        private set

    private val foregroundActivitiesCode: Int? = foregroundActivitiesTransaction()

    /** Looked up, not hard-coded: Android 14 put `onProcessStarted` first and moved every other code by one. */
    @SuppressLint("PrivateApi") // IProcessObserver is hidden; this runs as the shell, which may implement it.
    private fun foregroundActivitiesTransaction(): Int? =
        runCatching {
                HiddenApiBypass.getStaticFields(Class.forName("$DESCRIPTOR\$Stub"))
                    .firstOrNull { it.name == "TRANSACTION_onForegroundActivitiesChanged" }
                    ?.apply { isAccessible = true }
                    ?.getInt(null)
            }
            .getOrNull()

    private val binder =
        object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
                when (code) {
                    INTERFACE_TRANSACTION -> {
                        reply?.writeString(DESCRIPTOR)
                        true
                    }

                    foregroundActivitiesCode -> {
                        data.enforceInterface(DESCRIPTOR)
                        val _ = data.readInt() // pid
                        onChanged(data.readInt())
                        true
                    }

                    // The observer's other calls are oneway notices nothing here needs.
                    else -> super.onTransact(code, data, reply, flags)
                }
        }

    fun register(): Boolean {
        if (!isRegistered) isRegistered = foregroundActivitiesCode != null && callManager("registerProcessObserver")
        return isRegistered
    }

    fun unregister() {
        if (!isRegistered) return
        val _ = callManager("unregisterProcessObserver")
        isRegistered = false
    }

    @SuppressLint("PrivateApi") // as above
    private fun callManager(name: String): Boolean =
        runCatching {
                val _ = HiddenApiExemption.ensureExempted()
                val am = ActivityManager::class.java.getMethod("getService").invoke(null) ?: return false
                val iface = Class.forName(DESCRIPTOR)
                am.javaClass.getMethod(name, iface).invoke(am, proxy(iface))
                true
            }
            .getOrDefault(false)

    private fun proxy(iface: Class<*>): Any =
        Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, _ ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> DESCRIPTOR
                "hashCode" -> System.identityHashCode(binder)
                "equals" -> false
                else -> null
            }
        }

    private companion object {
        const val DESCRIPTOR = "android.app.IProcessObserver"
    }
}
