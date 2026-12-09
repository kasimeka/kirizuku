package moe.shizuku.manager.shell

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ClientWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import rikka.shizuku.Shizuku

object ShellBinderRequestHandler {

    fun handleRequest(context: Context, intent: Intent): Boolean {
        if (intent.action != "rikka.shizuku.intent.action.REQUEST_BINDER") {
            return false
        }

        val binder = intent.getBundleExtra("data")?.getBinder("binder") ?: return false
        val shizukuBinder = Shizuku.binder
        if (shizukuBinder == null) {
            Log.event(ClientEvent(ClientWhat.SHELL_BINDER_UNAVAILABLE))
        }

        val data = Parcel.obtain()
        return try {
            data.writeStrongBinder(shizukuBinder)
            data.writeString(context.applicationInfo.sourceDir)
            binder.transact(1, data, null, IBinder.FLAG_ONEWAY)
            true
        } catch (e: RemoteException) {
            Log.event(ClientEvent(ClientWhat.SHELL_BINDER_SEND_FAILED, error = ErrorClass.of(e)))
            false
        } finally {
            data.recycle()
        }
    }
}
