package moe.shizuku.manager.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.startForegroundSpecialUse

/**
 * [AdbStartRun] before the first unlock, when WorkManager's credential-encrypted database is unreadable. One attempt;
 * the unlock's start is the retry. LOCKED_BOOT_COMPLETED is exempt from the foreground-start restrictions, and
 * `specialUse` is not a type Android 15 refuses to boot receivers.
 */
class LockedBootStartService : Service() {

    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val method =
            intent?.getIntExtra(EXTRA_START_METHOD, ShizukuSettings.getStartMethod())
                ?: ShizukuSettings.getStartMethod()

        if (enterForeground(method)) {
            launchIfIdle(method)
        } else {
            AdbStartRun.releaseReservation()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @OptIn(DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC, for the reason below.
    private fun launchIfIdle(method: Int) {
        synchronized(lock) {
            if (job?.isActive == true) {
                AdbStartRun.releaseReservation()
                Diag.info(AppConstants.TAG, "Start before the unlock: one is already running")
                return
            }
            // ATOMIC: a DEFAULT job cancelled before dispatch never runs, skipping the finally blocks that release the
            // reservation and stop the service.
            job = scope.launch(start = CoroutineStart.ATOMIC) { runStart(method) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Whatever ends the attempt, the service must stop.
    private suspend fun runStart(method: Int) {
        val host =
            object : AdbStartRun.Host {
                override fun notify(state: WorkerState) =
                    ShizukuReceiverStarter.updateNotification(applicationContext, state, method)

                override suspend fun promoteToForeground() = Unit

                override fun promoteToForegroundAsync() = Unit

                override fun stoppedState(): WorkerState = WorkerState.STOPPED
            }

        try {
            val outcome = AdbStartRun(applicationContext, host, lockedStart = true).execute(method, reserved = true)
            if (outcome != AdbStartRun.Outcome.SUCCESS) afterFailure()
        } catch (e: CancellationException) {
            Diag.info(AppConstants.TAG, "Start before the unlock was cancelled")
            throw e
        } catch (e: Exception) {
            Diag.error(AppConstants.TAG, "Start before the unlock failed unexpectedly", e)
        } finally {
            // After the follow-up: the service keeps the process in the foreground until it is handed over.
            stopSelf()
        }
    }

    /** After the unlock nobody else will ask again. */
    private fun afterFailure() {
        if (applicationContext.isUserUnlockedCompat()) {
            Diag.info(
                AppConstants.TAG,
                "Start before the unlock failed and the user has unlocked since; starting normally",
            )
            ShizukuReceiverStarter.start(applicationContext, reason = "locked-start-failed")
        } else {
            Diag.info(AppConstants.TAG, "Start before the unlock failed; the unlock will start it")
        }
    }

    private fun enterForeground(method: Int): Boolean =
        try {
            val notification = ShizukuReceiverStarter.buildNotification(this, null, method)
            startForegroundSpecialUse(ShizukuReceiverStarter.NOTIFICATION_ID, notification)
            true
        } catch (e: IllegalStateException) {
            Diag.warn(AppConstants.TAG, "Start before the unlock could not enter the foreground", e)
            false
        } catch (e: SecurityException) {
            Diag.warn(AppConstants.TAG, "Start before the unlock could not enter the foreground", e)
            false
        }

    override fun onDestroy() {
        supervisor.cancel()
        synchronized(lock) { job = null }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_START_METHOD = "start_method"

        private val lock = Any()

        @Volatile private var job: Job? = null

        fun isRunning(): Boolean = job?.isActive == true

        /** Counted in flight from here, so a request before the service runs joins it. */
        fun start(context: Context, method: Int): Boolean {
            AdbStartRun.reserveAttempt()
            val started =
                try {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, LockedBootStartService::class.java).putExtra(EXTRA_START_METHOD, method),
                    )
                } catch (e: IllegalStateException) {
                    Diag.warn(AppConstants.TAG, "Start before the unlock could not start its service", e)
                    null
                } catch (e: SecurityException) {
                    Diag.warn(AppConstants.TAG, "Start before the unlock could not start its service", e)
                    null
                }
            if (started == null) {
                AdbStartRun.releaseReservation()
                return false
            }
            Diag.info(AppConstants.TAG, "Start before the unlock: service requested")
            return true
        }

        /**
         * [then] runs, on a background thread, once the run has really ended: its blocking calls ignore cancellation.
         */
        fun cancelRun(reason: String, then: () -> Unit) {
            val running = synchronized(lock) { job?.takeIf { it.isActive } }
            if (running == null) {
                then()
                return
            }
            Diag.info(AppConstants.TAG, "Cancelling the start before the unlock: $reason")
            running.invokeOnCompletion {
                CoroutineScope(Dispatchers.Default).launch { then() }
            }
            running.cancel()
        }
    }
}
