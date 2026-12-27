package moe.shizuku.manager.ext.foreground

import android.content.Context
import androidx.annotation.Keep
import kotlin.system.exitProcess
import moe.shizuku.manager.manage.ForegroundProcessObserver

/** Runs as the shell, which may watch every process; the app itself may not. */
@Keep
class FrontObserverService() : IFrontObserver.Stub() {

    @Suppress("UNUSED_PARAMETER") constructor(context: Context) : this()

    @Volatile private var callback: IFrontCallback? = null

    private val observer = ForegroundProcessObserver {
        val _ = runCatching { callback?.onMaybeChanged() }
    }

    override fun start(callback: IFrontCallback?): Boolean {
        this.callback = callback
        return observer.register()
    }

    override fun destroy() {
        observer.unregister()
        exitProcess(0)
    }
}
