package moe.shizuku.manager

import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import moe.shizuku.manager.stop.Background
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
import rikka.shizuku.server.ServerConstants
import rikka.shizuku.server.ktx.workerHandler

/**
 * Whether a call brings a server of the shell's. Any process of the shell's may call, so one without a server is none.
 */
internal fun isShellServerArriving(method: String, callingUid: Int, delivered: () -> IBinder?): Boolean =
    method == BinderDelivery.METHOD_SEND_BINDER &&
        callingUid == Process.SHELL_UID &&
        delivered()?.let { it.pingBinder() && it.interfaceDescriptor == Protocol.DESCRIPTOR } == true

/**
 * Whether [uid] may be the process of a user service. The shell's may not for a server that runs as root: they can read
 * the token on the command line of root's own, and one that came first would stand in its place.
 */
internal fun maySendUserService(uid: Int, ownUid: Int, hasRootServer: Boolean): Boolean =
    when (uid) {
        Process.ROOT_UID,
        ownUid -> true
        Process.SHELL_UID -> !hasRootServer
        else -> false
    }

internal fun isServerUid(uid: Int): Boolean = uid == Process.ROOT_UID || uid == Process.SHELL_UID

class ShizukuManagerProvider : ShizukuProvider() {

    companion object {
        private const val METHOD_SEND_USER_SERVICE = "sendUserService"
        private const val BINDER_WAIT_MS = 5000L

        /** Less than the server waits. */
        private const val APP_CREATED_MS_MAX = 2000L
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        when {
            extras == null -> null
            method == ServerConstants.METHOD_STOPPED_ELSEWHERE -> {
                if (!isServerUid(Binder.getCallingUid())) throw SecurityException("only the server tells of a stop")
                awaitAppCreated()
                Background.stoppedElsewhere(ShizukuApplication.appContext)
                Bundle()
            }
            method == METHOD_SEND_USER_SERVICE -> {
                val sender = Binder.getCallingUid()
                // Before its bundle is unparcelled or a provider thread waits up to [BINDER_WAIT_MS] for it.
                requireUserServiceSender(sender, hasRootServer = false)
                sendUserService(sender, extras)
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
     * Android starts a process for a provider's call and lets it through before the application is created, which opens
     * the settings and ends a stop from before a reboot. What is posted to the main thread comes after both.
     */
    private fun awaitAppCreated() {
        val created = CountDownLatch(1)
        val _ = Handler(Looper.getMainLooper()).post(created::countDown)
        val _ = created.await(APP_CREATED_MS_MAX, TimeUnit.MILLISECONDS)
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

    /** Whole uids, not app ids: the starter only ever calls user 0's provider, as the server's own uid. */
    private fun requireUserServiceSender(uid: Int, hasRootServer: Boolean) {
        if (!maySendUserService(uid, Process.myUid(), hasRootServer)) {
            throw SecurityException("uid $uid may not send a user service to this app")
        }
    }

    // Another app's bundle is unparcelled here: a malformed one must not take the provider down.
    @Suppress("TooGenericExceptionCaught")
    private fun sendUserService(sender: Int, extras: Bundle): Bundle? =
        try {
            UserServiceHandover.parse(extras)?.let { handover -> runBlocking { attachWhenRunning(sender, handover) } }
        } catch (e: Exception) {
            Log.event(ClientEvent(USER_SERVICE_SEND_FAILED, error = ErrorClass.of(e)))
            null
        }

    private suspend fun attachWhenRunning(sender: Int, handover: UserServiceHandover): Bundle? =
        try {
            withTimeout(BINDER_WAIT_MS) {
                ShizukuStateMachine.asFlow().first { it == RUNNING }
                requireUserServiceSender(sender, RootGrants.hasRootServer())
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
