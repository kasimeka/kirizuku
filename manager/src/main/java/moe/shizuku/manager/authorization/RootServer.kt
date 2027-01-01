package moe.shizuku.manager.authorization

import android.os.IBinder
import android.os.Process

/**
 * The server that runs as root, known by who handed its binder over. What a server says of itself does not tell: any
 * process of the shell's may hand one over, and say the same.
 */
internal class RootServer {
    @Volatile private var delivered: IBinder? = null

    fun onDelivered(callingUid: Int, binder: IBinder?) {
        if (callingUid == Process.ROOT_UID && binder != null) delivered = binder
    }

    fun isBehind(binder: IBinder?): Boolean = binder != null && binder == delivered
}
