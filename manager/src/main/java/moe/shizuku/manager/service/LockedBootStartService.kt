package moe.shizuku.manager.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.startForegroundSpecialUse

/**
 * [AdbStartRun] before the first unlock, when WorkManager's credential-encrypted database is unreadable. With the
 * watchdog on it also stands in for the watchdog until the unlock ([decideLockedBootNext]); otherwise it is one attempt
 * and the unlock's start is the retry. LOCKED_BOOT_COMPLETED is exempt from the foreground-start restrictions, and
 * `specialUse` is not a type Android 15 refuses to boot receivers.
 */
class LockedBootStartService : Service() {

    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor + Dispatchers.IO)

    private val unlocked = CompletableDeferred<Unit>()
    private val unlockReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_UNLOCKED) unlocked.complete(Unit)
            }
        }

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
            startUntilDone(method, host)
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

    private suspend fun startUntilDone(method: Int, host: AdbStartRun.Host) {
        val breaker = StartCircuitBreaker(WatchdogService.BREAKER_MAX_ATTEMPTS, WatchdogService.BREAKER_WINDOW_MS)
        // The first run was reserved by [start].
        var next = runAndWatch(method, host, breaker)
        while (next == LockedBootNext.START_AGAIN) {
            Diag.info(AppConstants.TAG, "Shizuku is down before the unlock; starting it again")
            untilUnlockedOr { delay(RETRY_DELAY_MS) }
            next =
                if (applicationContext.isUserUnlockedCompat()) {
                    LockedBootNext.HAND_OVER
                } else {
                    AdbStartRun.reserveAttempt()
                    runAndWatch(method, host, breaker)
                }
        }
        when (next) {
            LockedBootNext.STOP,
            LockedBootNext.HAND_OVER -> if (!ShizukuStateMachine.isRunning()) afterFailure()
            LockedBootNext.STOPPED_DELIBERATELY ->
                Diag.info(AppConstants.TAG, "Shizuku was stopped deliberately before the unlock; not starting it again")
            LockedBootNext.GIVE_UP ->
                Diag.warn(
                    AppConstants.TAG,
                    "Start before the unlock gave up: ${WatchdogService.BREAKER_MAX_ATTEMPTS} starts in under " +
                        "${WatchdogService.BREAKER_WINDOW_MS.milliseconds.inWholeMinutes} min; the unlock will start it",
                )
            LockedBootNext.START_AGAIN -> Unit // The loop above ends only on another.
        }
    }

    private suspend fun runAndWatch(method: Int, host: AdbStartRun.Host, breaker: StartCircuitBreaker): LockedBootNext {
        val outcome = AdbStartRun(applicationContext, host, lockedStart = true).execute(method, reserved = true)
        val watchdog = ShizukuSettings.getWatchdog()
        if (outcome == AdbStartRun.Outcome.SUCCESS && watchdog) {
            host.notify(WorkerState.WATCHING_UNTIL_UNLOCK)
            untilUnlockedOr { ShizukuStateMachine.asFlow().first { it != ShizukuStateMachine.State.RUNNING } }
        }
        val running = ShizukuStateMachine.isRunning()
        return decideLockedBootNext(
            watchdog = watchdog,
            manuallyStopped = ShizukuSettings.getManuallyStopped(),
            userUnlocked = applicationContext.isUserUnlockedCompat(),
            breakerOpened = !running && breaker.record(SystemClock.elapsedRealtime()),
        )
    }

    private suspend fun untilUnlockedOr(other: suspend () -> Unit) = coroutineScope {
        val otherDone = launch { other() }
        select {
            unlocked.onAwait {}
            otherDone.onJoin {}
        }
        coroutineContext.cancelChildren()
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

    override fun onCreate() {
        super.onCreate()
        registerNotExportedReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        // Unlocked before the registration: the broadcast has already gone.
        if (isUserUnlockedCompat()) unlocked.complete(Unit)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(unlockReceiver) }
        supervisor.cancel()
        synchronized(lock) { job = null }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_START_METHOD = "start_method"

        /** The watchdog's cooldown between restarts. */
        private const val RETRY_DELAY_MS = 15_000L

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
