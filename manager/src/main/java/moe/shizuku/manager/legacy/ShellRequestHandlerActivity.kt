package moe.shizuku.manager.legacy

import android.os.Build
import android.os.Bundle
import android.os.Process
import moe.shizuku.manager.app.AppActivity
import moe.shizuku.manager.shell.ShellBinderRequestHandler

class ShellRequestHandlerActivity : AppActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val callerUid =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                launchedFromUid.takeIf { it >= 0 } ?: Process.myUid()
            } else {
                Process.myUid()
            }
        ShellBinderRequestHandler.handleRequest(this, intent, callerUid)
        finish()
    }
}
