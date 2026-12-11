package moe.shizuku.manager.shell

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import rikka.shizuku.Shizuku

object ShellBinderRequestHandler {

    fun handleRequest(context: Context, intent: Intent, callerUid: Int = Process.myUid()): Boolean {
        if (intent.action != "rikka.shizuku.intent.action.REQUEST_BINDER") {
            return false
        }

        val binder = intent.getBundleExtra("data")?.getBinder("binder") ?: return false
        val shizukuBinder = Shizuku.binder
        val servedUserIds =
            if (shizukuBinder != null) {
                runCatching { AuthorizationManager.accessState() }
                    .getOrNull()
                    ?.let { state -> state.users.filter { state.policy.serves(it.kind) }.map { it.id }.toSet() }
            } else {
                null
            }
        val decision =
            decideShellBinder(
                hasBinder = shizukuBinder != null,
                callerUserId = userIdFromUid(callerUid),
                servedUserIds = servedUserIds,
            )
        if (decision != ShellBinderDecision.Allow || shizukuBinder == null) {
            Log.event(ClientEvent(SHELL_BINDER_UNAVAILABLE))
            return false
        }

        val data = Parcel.obtain()
        return try {
            data.writeStrongBinder(shizukuBinder)
            data.writeString(context.applicationInfo.sourceDir)
            binder.transact(1, data, null, IBinder.FLAG_ONEWAY)
            true
        } catch (e: RemoteException) {
            Log.event(ClientEvent(SHELL_BINDER_SEND_FAILED, error = ErrorClass.of(e)))
            false
        } finally {
            data.recycle()
        }
    }
}
