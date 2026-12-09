package moe.shizuku.manager.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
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
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.log.CancelReason
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.LockedBoot
import moe.shizuku.manager.log.LockedBootEnd
import moe.shizuku.manager.log.LockedBootServiceEvent
import moe.shizuku.manager.log.LockedBootServiceWhat
import moe.shizuku.manager.log.LockedBootStep
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.startMethodOf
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

    /** What asked for this run, carried by the intent, so the run's records are filed under the request. */
    private class Asked(val method: Int, val trigger: StartTrigger, val request: RecordId?)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val method =
            intent?.getIntExtra(EXTRA_START_METHOD, ShizukuSettings.getStartMethod())
                ?: ShizukuSettings.getStartMethod()
        val trigger =
            intent?.getStringExtra(EXTRA_TRIGGER).let { name -> StartTrigger.entries.firstOrNull { it.name == name } }
        val request = intent?.takeIf { it.hasExtra(EXTRA_REQUEST) }?.getLongExtra(EXTRA_REQUEST, 0L)?.let(::RecordId)
        val asked = Asked(method, trigger ?: StartTrigger.UNSPECIFIED, request)

        if (enterForeground(method)) {
            launchIfIdle(asked)
        } else {
            AdbStartRun.releaseReservation()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @OptIn(DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC, for the reason below.
    private fun launchIfIdle(asked: Asked) {
        synchronized(lock) {
            if (job?.isActive == true) {
                AdbStartRun.releaseReservation()
                Log.event(LockedBootServiceEvent(LockedBootServiceWhat.ALREADY_RUNNING))
                return
            }
            // ATOMIC: a DEFAULT job cancelled before dispatch never runs, skipping the finally blocks that release the
            // reservation and stop the service.
            job = scope.launch(start = CoroutineStart.ATOMIC) { runStart(asked) }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Whatever ends the attempt, the service must stop.
    private suspend fun runStart(asked: Asked) {
        val host =
            object : AdbStartRun.Host {
                override fun notify(state: WorkerState) =
                    ShizukuReceiverStarter.updateNotification(applicationContext, state, asked.method)

                override suspend fun promoteToForeground() = Unit

                override fun promoteToForegroundAsync() = Unit

                override fun stoppedState(): WorkerState = WorkerState.STOPPED
            }

        val record = LockedBoot(startMethodOf(asked.method))
        try {
            Log.work(record, asked.request) { startUntilDone(asked, host, record) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Already in the run's record, which Log.work wrote.
        } finally {
            // After the follow-up: the service keeps the process in the foreground until it is handed over.
            stopSelf()
        }
    }

    private suspend fun startUntilDone(asked: Asked, host: AdbStartRun.Host, record: LockedBoot) {
        val breaker = StartCircuitBreaker(WatchdogService.BREAKER_MAX_ATTEMPTS, WatchdogService.BREAKER_WINDOW_MS)
        // The first run was reserved by [start].
        var next = runAndWatch(asked, host, breaker, record)
        while (next == LockedBootNext.START_AGAIN) {
            untilUnlockedOr { delay(RETRY_DELAY_MS) }
            next =
                if (applicationContext.isUserUnlockedCompat()) {
                    LockedBootNext.HAND_OVER.also { record.steps.add(it.logged()) }
                } else {
                    AdbStartRun.reserveAttempt()
                    runAndWatch(asked, host, breaker, record)
                }
        }
        record.end =
            when (next) {
                LockedBootNext.STOP,
                LockedBootNext.HAND_OVER ->
                    if (ShizukuStateMachine.isRunning()) LockedBootEnd.RUNNING_AT_HAND_OVER else afterFailure()
                LockedBootNext.STOPPED_DELIBERATELY -> LockedBootEnd.STOPPED_DELIBERATELY
                LockedBootNext.GIVE_UP -> LockedBootEnd.GAVE_UP
                // The loop above ends only on another.
                LockedBootNext.START_AGAIN -> null
            }
    }

    private suspend fun runAndWatch(
        asked: Asked,
        host: AdbStartRun.Host,
        breaker: StartCircuitBreaker,
        record: LockedBoot,
    ): LockedBootNext {
        record.starts++
        val run = AdbStartRun(applicationContext, host, asked.method, asked.trigger, asked.request, lockedStart = true)
        val outcome = run.execute(reserved = true)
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
            .also { record.steps.add(it.logged()) }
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
    private fun afterFailure(): LockedBootEnd =
        if (applicationContext.isUserUnlockedCompat()) {
            ShizukuReceiverStarter.start(applicationContext, trigger = StartTrigger.LOCKED_START_FAILED)
            LockedBootEnd.STARTED_NORMALLY_AFTER_UNLOCK
        } else {
            LockedBootEnd.LEFT_FOR_UNLOCK
        }

    private fun enterForeground(method: Int): Boolean =
        try {
            val notification = ShizukuReceiverStarter.buildNotification(this, null, method)
            startForegroundSpecialUse(ShizukuReceiverStarter.NOTIFICATION_ID, notification)
            true
        } catch (e: IllegalStateException) {
            Log.event(LockedBootServiceEvent(LockedBootServiceWhat.FOREGROUND_REFUSED, error = ErrorClass.of(e)))
            false
        } catch (e: SecurityException) {
            Log.event(LockedBootServiceEvent(LockedBootServiceWhat.FOREGROUND_REFUSED, error = ErrorClass.of(e)))
            false
        }

    override fun onCreate() {
        super.onCreate()
        registerNotExportedReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        // Unlocked before the registration: the broadcast has already gone.
        if (isUserUnlockedCompat()) unlocked.complete(Unit)
    }

    override fun onDestroy() {
        val _ = runCatching { unregisterReceiver(unlockReceiver) }
        supervisor.cancel()
        synchronized(lock) { job = null }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_START_METHOD = "start_method"
        private const val EXTRA_TRIGGER = "trigger"
        private const val EXTRA_REQUEST = "request"

        /** The watchdog's cooldown between restarts. */
        private const val RETRY_DELAY_MS = 15_000L

        private val lock = Any()

        @Volatile private var job: Job? = null

        fun isRunning(): Boolean = job?.isActive == true

        /** Counted in flight from here, so a request before the service runs joins it. */
        fun start(context: Context, method: Int, trigger: StartTrigger, request: RecordId): Boolean {
            AdbStartRun.reserveAttempt()
            val intent =
                Intent(context, LockedBootStartService::class.java)
                    .putExtra(EXTRA_START_METHOD, method)
                    .putExtra(EXTRA_TRIGGER, trigger.name)
                    .putExtra(EXTRA_REQUEST, request.value)
            val started =
                try {
                    ContextCompat.startForegroundService(context, intent)
                } catch (e: IllegalStateException) {
                    Log.event(LockedBootServiceEvent(LockedBootServiceWhat.SERVICE_REFUSED, error = ErrorClass.of(e)))
                    null
                } catch (e: SecurityException) {
                    Log.event(LockedBootServiceEvent(LockedBootServiceWhat.SERVICE_REFUSED, error = ErrorClass.of(e)))
                    null
                }
            if (started == null) {
                AdbStartRun.releaseReservation()
                return false
            }
            return true
        }

        /**
         * [then] runs, on a background thread, once the run has really ended: its blocking calls ignore cancellation.
         */
        fun cancelRun(reason: CancelReason, then: () -> Unit) {
            val running = synchronized(lock) { job?.takeIf { it.isActive } }
            if (running == null) {
                then()
                return
            }
            Log.event(LockedBootServiceEvent(LockedBootServiceWhat.CANCELLING, reason))
            running.invokeOnCompletion {
                CoroutineScope(Dispatchers.Default).launch { then() }
            }
            running.cancel()
        }
    }
}

internal fun LockedBootNext.logged(): LockedBootStep =
    when (this) {
        LockedBootNext.START_AGAIN -> LockedBootStep.START_AGAIN
        LockedBootNext.STOP -> LockedBootStep.STOP
        LockedBootNext.STOPPED_DELIBERATELY -> LockedBootStep.STOPPED_DELIBERATELY
        LockedBootNext.HAND_OVER -> LockedBootStep.HAND_OVER
        LockedBootNext.GIVE_UP -> LockedBootStep.GIVE_UP
    }
