package rikka.shizuku.server

import android.content.pm.ILauncherApps
import android.content.pm.IOnAppsChangedListener
import android.os.Binder
import android.os.Parcel
import android.os.ServiceManager
import android.system.Os
import java.lang.reflect.Proxy
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kirizuku.log.ShellUser
import rikka.shizuku.server.ktx.workerHandler

/** After the news, for an old APK that is deleted only once the package manager has told of the new one. */
private val LOOKS_MS = longArrayOf(0L, 1000L, 5000L)

/**
 * Android's news of installed, updated and removed apps, in the main user and its profiles. Since Android 17 the shell
 * user may not watch the folders of installed apps, and the refused watch says nothing.
 *
 * Android gives the news to callers that name a package of their own, which root has none of; root may watch folders.
 */
internal object PackageNews {

    /** Calls [look] on the worker thread after each news, a few times over [LOOKS_MS]. */
    fun follow(look: () -> Unit) {
        if (Os.getuid() != ShellUser.UID) return
        val looks = Runnable(look)
        val listener =
            object : Binder() {
                // Which news it is, and of which app, is left unread: the numbers of the calls differ between Androids.
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) {
                        return super.onTransact(code, data, reply, flags)
                    }
                    workerHandler.removeCallbacks(looks)
                    LOOKS_MS.forEach {
                        val _ = workerHandler.postDelayed(looks, it)
                    }
                    return true
                }
            }
        val type = IOnAppsChangedListener::class.java
        val stub =
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
                if (method.name == "asBinder") listener else null
            }
        try {
            ILauncherApps.Stub.asInterface(ServiceManager.getService("launcherapps"))
                .addOnAppsChangedListener("com.android.shell", stub as IOnAppsChangedListener)
        } catch (
            // An update is then noticed only where folders may be watched.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.PackageListenerFailed(tr))
        }
    }
}
