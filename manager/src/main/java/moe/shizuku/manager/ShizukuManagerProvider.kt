package moe.shizuku.manager

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.log.ClientEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.start.endRootServer
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.utils.ServerInput
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.ShizukuProvider
import rikka.shizuku.protocol.BinderDelivery
import rikka.shizuku.protocol.Protocol
import rikka.shizuku.protocol.UserServiceHandover
import rikka.shizuku.protocol.deliveredBinder
import rikka.shizuku.protocol.deliveryBundle
import rikka.shizuku.server.ktx.workerHandler

/**
 * Whether a call brings a server of the shell's. Any process of the shell's may call, so one without a server is none.
 */
internal fun isShellServerArriving(method: String, callingUid: Int, delivered: () -> IBinder?): Boolean =
    method == BinderDelivery.METHOD_SEND_BINDER &&
        callingUid == Process.SHELL_UID &&
        delivered()?.let { it.pingBinder() && it.interfaceDescriptor == Protocol.DESCRIPTOR } == true

class ShizukuManagerProvider : ShizukuProvider() {

    companion object {
        private const val METHOD_SEND_USER_SERVICE = "sendUserService"
        private const val BINDER_WAIT_MS = 5000L
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        when {
            extras == null -> null
            method == METHOD_SEND_USER_SERVICE -> {
                requireUserServiceCaller()
                sendUserService(extras)
            }
            else -> {
                if (isShellServerArriving(method, Binder.getCallingUid()) { extras.deliveredBinder() }) {
                    makeRoomForShellServer()
                }
                if (method == BinderDelivery.METHOD_SEND_BINDER) {
                    // Before the library tells of it, as the choices about root are then settled with it.
                    RootGrants.rootServer.onDelivered(Binder.getCallingUid(), extras.deliveredBinder())
                }
                super.call(method, arg, extras)
            }
        }

    /**
     * A start from a computer cannot end a server that runs as root, and that one would go on beside it, unseen: the
     * library keeps the binder that it has.
     */
    private fun makeRoomForShellServer() {
        if (liveServerKind() != ROOT) return
        WatchdogGuard.expectDeath()
        ShizukuStateMachine.tell(ServerInput.StartBegan(byUser = false))
        val _ = endRootServer()
    }

    /**
     * Only the server's user-service process (the shell's, or root's) and this app send one: any other app is refused
     * before its bundle is unparcelled or a provider thread waits up to [BINDER_WAIT_MS] for it. Whole uids, not app
     * ids: the starter only ever calls user 0's provider, as the server's own uid.
     */
    private fun requireUserServiceCaller() {
        val calling = Binder.getCallingUid()
        if (calling != Process.ROOT_UID && calling != Process.SHELL_UID && calling != Process.myUid()) {
            throw SecurityException("uid $calling may not send a user service to this app")
        }
    }

    // Another app's bundle is unparcelled here: a malformed one must not take the provider down.
    @Suppress("TooGenericExceptionCaught")
    private fun sendUserService(extras: Bundle): Bundle? =
        try {
            UserServiceHandover.parse(extras)?.let { handover -> runBlocking { attachWhenRunning(handover) } }
        } catch (e: Exception) {
            Log.event(ClientEvent(USER_SERVICE_SEND_FAILED, error = ErrorClass.of(e)))
            null
        }

    private suspend fun attachWhenRunning(handover: UserServiceHandover): Bundle? =
        try {
            withTimeout(BINDER_WAIT_MS) {
                ShizukuStateMachine.asFlow().first { it == RUNNING }
                withContext(workerHandler.asCoroutineDispatcher()) { attach(handover) }
            }
        } catch (e: TimeoutCancellationException) {
            Log.event(ClientEvent(BINDER_TIMEOUT, error = ErrorClass.of(e)))
            null
        }

    // A binder call rethrows whatever the server threw, so the set is open.
    @Suppress("TooGenericExceptionCaught")
    private fun attach(handover: UserServiceHandover): Bundle? =
        try {
            ShizukuManager.attachUserService(handover)
            Shizuku.binder?.let(::deliveryBundle)
        } catch (e: Exception) {
            Log.event(ClientEvent(USER_SERVICE_ATTACH_FAILED, error = ErrorClass.of(e)))
            null
        }
}
