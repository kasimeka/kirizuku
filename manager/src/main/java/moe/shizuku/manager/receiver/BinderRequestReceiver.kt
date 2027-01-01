package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ClientWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.shell.ShellBinderRequestHandler
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.ShizukuStateMachine

class BinderRequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "rikka.shizuku.intent.action.REQUEST_BINDER") return

        // On Android 14+, require kernel-verified sender identity (kish opts in via setShareIdentityEnabled(true)).
        val callerUid =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                sentFromUid.takeIf { it >= 0 }
            } else {
                Process.myUid()
            }
        ShellBinderRequestHandler.handleRequest(context, intent, callerUid)

        // Auto wake-up: an app asked for the binder while the server is down.
        // Start it in the background, but only when the user enabled start on
        // boot and did not deliberately stop Shizuku.
        val what =
            when {
                ShizukuStateMachine.isRunning() -> ClientWhat.BINDER_REQUESTED
                !BackgroundPart.START.mayRunNow() -> ClientWhat.BINDER_REQUEST_NO_START_STOPPED
                !ShizukuSettings.startsOnBoot() -> ClientWhat.BINDER_REQUEST_NO_START_NOT_WANTED
                else -> ClientWhat.BINDER_REQUEST_STARTS_SERVER
            }
        // Who is waiting for the binder is the other end of the boot's timeline: the start says when the server came
        // up,
        // this says when somebody needed it.
        Log.event(ClientEvent(what, requester(intent)?.let(::PackageName)))
        if (what == BINDER_REQUEST_STARTS_SERVER) {
            ShizukuReceiverStarter.start(context, trigger = BINDER_REQUEST)
        }
    }

    /**
     * The package the request names, when it names one. The shell loader sends it from the shell, which has no package,
     * and an app that opts in to sharing its identity is the only other source, so no sender is the common answer.
     */
    private fun requester(intent: Intent): String? =
        intent.`package` ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromPackage else null
}
