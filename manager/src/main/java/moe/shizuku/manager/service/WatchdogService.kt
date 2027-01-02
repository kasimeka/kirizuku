package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.QueuedStartCancel
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartMethod
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.log.Watchdog
import moe.shizuku.manager.log.WatchdogDecision
import moe.shizuku.manager.log.WatchdogRestart
import moe.shizuku.manager.log.WatchdogServiceEvent
import moe.shizuku.manager.log.WatchdogServiceWhat
import moe.shizuku.manager.log.WatchdogTrigger
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.StartNowDecision
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver
import moe.shizuku.manager.receiver.decideStartNow
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.applyPostStartToggles
import moe.shizuku.manager.start.comesBackWith
import moe.shizuku.manager.start.runningAsLabel
import moe.shizuku.manager.start.runningAsSuffix
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.logged
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingService
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse
import moe.shizuku.manager.worker.AdbStartWorker

class WatchdogService : Service() {

    private val serviceScope = guardedScope(Dispatchers.Main)
    private var recoveryJob: Job? = null
    private var pendingRestart = false

    /**
     * The queue holds the last restart back until there is Wi-Fi. Over when the queued start begins, however it ends.
     */
    @Volatile private var isQueuedForWifi = false

    @Volatile private var restartJob: Job? = null

    /** Set while the user owes a notification that an outage is over. */
    @Volatile private var awaitingRecovery = false

    private fun restartMethod() = ShizukuSettings.getLastServer().comesBackWith(ShizukuSettings.getStartMethod())

    private val restartClaim = RestartClaim(STALE_RESTART_MS)

    private val cooldown = RestartCooldown(RESTART_COOLDOWN_MS)

    /** The look at a death the cooldown deferred, while one is waiting. */
    @Volatile private var cooldownJob: Job? = null

    private val breaker = StartCircuitBreaker(BREAKER_MAX_ATTEMPTS, BREAKER_WINDOW_MS)

    private val stateListener: (ShizukuStateMachine.State) -> Unit = { state ->
        // The expected-death mark is not cleared on RUNNING: during a replacement the sticky binder reports RUNNING an
        // instant before the death the mark is for. The mark carries its own deadline.
        when (state) {
            CRASHED -> {
                syncRecoveryLoop(running = false)
                val record = Watchdog(SERVER_DIED, seen = CRASHED)
                Log.work(record) { id ->
                    when {
                        WatchdogGuard.isShuttingDown() -> record.decision = NOTHING_SHUTTING_DOWN

                        WatchdogGuard.consumeExpectedDeath() -> record.decision = NOTHING_EXPECTED_DEATH

                        !BackgroundPart.START.mayRunNow() -> record.decision = NOTHING_STOPPED_ON_PURPOSE

                        // The hide took the transport away; a start would write the toggle back on. The watch asks
                        // itself.
                        HidingWatchService.holdsBackStart(restartMethod()) -> {
                            record.decision = WAIT_FOR_HIDING
                            record.retryArmed = true
                            pendingRestart = true
                        }

                        else -> {
                            showCrashNotification()
                            awaitingRecovery = true
                            attemptRestart(record, id)
                        }
                    }
                }
            }

            RUNNING -> {
                syncRecoveryLoop(running = true)
                pendingRestart = false
                isQueuedForWifi = false
                // Unconditional: a server back by any route proves the counted failures were not permanent.
                breaker.reset()
                WatchdogGuard.startWanted()
                if (awaitingRecovery) {
                    awaitingRecovery = false
                    showRecoveryNotification()
                }
            }

            else -> {
                // Another start than the queued one.
                if (state == STARTING) isQueuedForWifi = false
                syncRecoveryLoop(running = false)
            }
        }
    }

    /** Restarts made with the screen off often fail (mDNS needs it on), and the worker's backoff then grows. */
    private val screenOnReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_USER_PRESENT) return
                if (pendingRestart) {
                    val record = Watchdog(SCREEN_UNLOCKED, seen = ShizukuStateMachine.get().logged())
                    Log.work(record) { id -> attemptRestart(record, id) }
                } else {
                    // Catches deaths whose CRASHED was never observed (the manager process was dead at the time).
                    checkServerAndRestartIfDead(SCREEN_UNLOCKED)
                }
            }
        }

    /** ACTION_SHUTDOWN arrives before processes are stopped, so the server's death that follows is not a crash. */
    private val shutdownReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_SHUTDOWN) return
                WatchdogGuard.shutdownStarted()
                Log.event(Watchdog(SHUTDOWN, decision = NOTED_SHUTDOWN))
            }
        }

    /** CRASHED is lost when the manager process was dead at the death, and the state machine boots as STOPPED. */
    internal fun checkServerAndRestartIfDead(trigger: WatchdogTrigger) {
        serviceScope.launch {
            // Lets a sticky binder delivered right after process start flip the state to RUNNING first.
            delay(BINDER_GRACE_MS)
            if (!BackgroundPart.START.mayRunNow()) return@launch
            if (!ShizukuSettings.isWatchdogStartAllowed()) {
                Log.event(Watchdog(trigger, decision = NOTHING_NOT_ALLOWED_SINCE_BOOT))
                return@launch
            }
            if (WatchdogGuard.isExpectingDeath()) return@launch
            when (ShizukuStateMachine.get()) {
                // Waited on rather than skipped: a state stuck there would otherwise disable this check forever.
                STARTING,
                CALLED_OFF,
                STOPPING,
                EXITING,
                SENT_AWAY,
                PORT_CLOSING -> {
                    delay(IN_FLIGHT_GRACE_MS)
                    if (!BackgroundPart.START.mayRunNow()) return@launch
                }
                else -> Unit
            }
            val before = ShizukuStateMachine.get()
            val seen = ShizukuStateMachine.update()
            // A death that this look found went to the state listener.
            if (seen != RUNNING && !(before == RUNNING && seen == CRASHED)) {
                val record = Watchdog(trigger, seen = seen.logged())
                Log.work(record) { id -> attemptRestart(record, id) }
            }
        }
    }

    /**
     * Polls only while the server is down: a phone in use is never unlocked, so the unlock trigger alone misses it. Not
     * after a deliberate stop, or once it has given up or waits for Wi-Fi, which only a start ends: polling then would
     * wake every 30 s just to skip.
     */
    private fun syncRecoveryLoop(running: Boolean) {
        if (running || !mayRecover()) {
            recoveryJob?.cancel(null)
            recoveryJob = null
            return
        }
        if (recoveryJob != null) return
        recoveryJob = serviceScope.launch {
            try {
                while (isActive && !ShizukuStateMachine.isRunning() && mayRecover()) {
                    delay(RECOVERY_POLL_MS)
                    if (mayRecover() && !ShizukuStateMachine.isRunning()) {
                        checkServerAndRestartIfDead(RECOVERY_POLL)
                    }
                }
            } finally {
                // Unless the next loop is already there.
                if (recoveryJob === coroutineContext.job) recoveryJob = null
            }
        }
    }

    private fun mayRecover(): Boolean =
        BackgroundPart.START.mayRunNow() &&
            ShizukuSettings.isWatchdogStartAllowed() &&
            !breaker.open &&
            !WatchdogGuard.isRootNotGiven() &&
            !isQueuedForWifi

    private class Skip(val decision: WatchdogDecision, val armsRetry: Boolean = false)

    /** Decides into [record], whose id the restart it makes is filed under. */
    internal fun attemptRestart(record: Watchdog, id: RecordId) {
        val now = SystemClock.elapsedRealtime()
        record.breakerAttempts = breaker.count
        val skip = skipReason(now)
        if (skip != null) {
            record.decision = skip.decision
            record.retryArmed = skip.armsRetry
            if (skip.armsRetry) pendingRestart = true
            if (skip.decision == SKIP_COOLDOWN) lookAgainAfterCooldown(now)
            return
        }
        record.decision =
            when (restartClaim.take(now)) {
                BUSY -> SKIP_RESTART_IN_FLIGHT
                TAKEN_OVER_STALE -> RESTART_OVER_STALE_CLAIM
                TAKEN -> RESTART
            }
        if (record.decision == SKIP_RESTART_IN_FLIGHT) return
        cooldown.restarted(now)
        if (recordAttempt(now)) record.decision = GIVE_UP
        record.breakerAttempts = breaker.count
        val restart = WatchdogRestart(queuedStart = cancelQueuedStart())

        val hasBegun = AtomicBoolean()
        val job = serviceScope.launch {
            hasBegun.set(true)
            Log.work(restart, id) { restartId ->
                restartNow(restart, restartId)
                verifyRestart(restart)
            }
        }
        restartJob = job
        // One called off before it began never gets to its own release.
        val _ = job.invokeOnCompletion { if (!hasBegun.get()) restartClaim.release() }
    }

    private fun skipReason(now: Long): Skip? {
        val deliberate = Skip(SKIP_DELIBERATE)
        return when {
            WatchdogGuard.isShuttingDown() -> Skip(SKIP_SHUTTING_DOWN)
            WatchdogGuard.isExpectingDeath() || !BackgroundPart.START.mayRunNow() -> deliberate
            else ->
                when (startNowDecision()) {
                    START,
                    START_LOCKED -> laterSkipReason(now)
                    SKIP_STOPPED -> deliberate
                    SKIP_NOT_WANTED -> Skip(SKIP_NOT_RUN_SINCE_BOOT)
                    DEFER_UNTIL_UNLOCK -> Skip(DEFER_UNTIL_UNLOCK, armsRetry = true)
                }
        }
    }

    /**
     * Before the first unlock neither WorkManager nor a TCP connection is available; the unlock restarts the watchdog.
     * A start with Root needs neither, nor does a USB start with the TCP port already open.
     */
    private fun startNowDecision(): StartNowDecision =
        decideStartNow(
            applicationContext.isUserUnlockedCompat(),
            ShizukuSettings.isWatchdogStartAllowed(),
            manuallyStopped = !BackgroundPart.START.mayRunNow(),
            canStartLocked =
                when (restartMethod()) {
                    ROOT -> true
                    USB -> EnvironmentUtils.getAdbTcpPort() > 0
                    WIRELESS,
                    LOOPBACK -> false
                },
        )

    private fun laterSkipReason(now: Long): Skip? =
        when {
            breaker.open -> Skip(SKIP_BREAKER_OPEN)

            WatchdogGuard.isRootNotGiven() -> Skip(SKIP_ROOT_NOT_GIVEN)

            // It runs by itself once there is Wi-Fi; asking again would only count as one more failure.
            isQueuedForWifi -> Skip(SKIP_WAITING_FOR_WIFI)

            HidingWatchService.holdsBackStart(restartMethod()) -> Skip(SKIP_HIDING, armsRetry = true)

            // Forcing a start cancels the queued work, which would kill a Loopback start that needs minutes, or put a
            // second starter over the boot receiver's.
            AdbStartRun.startInProgress() -> Skip(SKIP_START_IN_FLIGHT, armsRetry = true)

            cooldown.remainingMs(now) != null -> Skip(SKIP_COOLDOWN, armsRetry = true)

            else -> null
        }

    /**
     * A death inside the cooldown is looked at again when it ends, rather than left to the recovery poll: on a phone
     * roaming between access points every roam takes the server down, often within seconds of the last restart.
     */
    private fun lookAgainAfterCooldown(now: Long) {
        val left = cooldown.remainingMs(now) ?: return
        if (cooldownJob?.isCompleted == false) return
        cooldownJob = serviceScope.launch {
            delay(left)
            checkServerAndRestartIfDead(COOLDOWN_ENDED)
        }
    }

    /**
     * So the restart does not inherit the queued work's backoff. Must not throw: the claim is released only by the
     * launch's finally, and WorkManager before the first unlock does throw.
     */
    private fun cancelQueuedStart(): QueuedStartCancel =
        if (applicationContext.ensureWorkManager()) {
            AdbStartWorker.cancel(applicationContext)
                .fold(onSuccess = { QueuedStartCancel.CANCELLED }, onFailure = { QueuedStartCancel.FAILED })
        } else {
            NO_WORK_MANAGER
        }

    @Suppress("TooGenericExceptionCaught") // Any failure of the direct start falls back to the ordinary one.
    private suspend fun restartNow(restart: WatchdogRestart, restartId: RecordId) {
        try {
            val tcpPort = Port.of(EnvironmentUtils.getAdbTcpPort())
            val usbMethod = restartMethod() == ShizukuSettings.StartMethod.USB
            // Only for USB: a wireless setup restarted over the TCP port would report itself as USB debugging.
            if (usbMethod && tcpPort != null && EnvironmentUtils.usbDebuggingState().mayBeOn) {
                pendingRestart = false
                restart.route = DIRECT
                val start = Start(USB, WATCHDOG_DIRECT)
                Log.work(start, restartId) {
                    AdbStarter.startAdb(applicationContext, AdbEndpoint.ClassicTcp(tcpPort), start)
                    Starter.waitForBinder()
                    AdbStarter.recordStartedPids(start)
                    start.outcome = STARTED
                    withContext(Dispatchers.IO) { applyPostStartToggles(applicationContext) }
                }
            } else {
                pendingRestart = true
                restart.route = QUEUED
                queueStart(WATCHDOG_RESTART)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            restart.directError = ErrorClass.of(e)
            restart.route = FALLBACK_QUEUED
            pendingRestart = true
            // Otherwise the fallback would join the failed start still inside its STARTING grace.
            if (ShizukuStateMachine.markStartFailed() != RUNNING) queueStart(WATCHDOG_FALLBACK)
        } finally {
            restartClaim.release()
        }
    }

    private fun queueStart(trigger: StartTrigger) {
        val handling =
            ShizukuReceiverStarter.start(
                applicationContext,
                forceStart = true,
                startMethod = restartMethod(),
                trigger = trigger,
            )
        isQueuedForWifi = handling == RequestHandling.QUEUED_WAITING_FOR_WIFI && !EnvironmentUtils.isWifiConnected()
        syncRecoveryLoop(running = ShizukuStateMachine.isRunning())
    }

    /** Counted from the start's end, not the request: through the worker the request returns at once. */
    private suspend fun verifyRestart(restart: WatchdogRestart) {
        delay(RECOVERY_CHECK_MS)
        awaitStartEnd()
        withTimeoutOrNull(SERVER_BOOT_GRACE_MS) {
            ShizukuStateMachine.asFlow().first { it == RUNNING }
        }
        ShizukuStateMachine.update()
        restart.outcome =
            when {
                ShizukuStateMachine.isRunning() -> BACK
                ShizukuSettings.getStopMark() != NONE -> STOPPED_BY_USER
                else -> NOT_BACK
            }
        when (restart.outcome) {
            BACK -> pendingRestart = false
            // The retry stays armed.
            NOT_BACK -> pendingRestart = true
            STOPPED_BY_USER,
            null -> Unit
        }
    }

    private suspend fun awaitStartEnd() {
        var waited = 0L
        while (waited < StartTransport.START_MS_MAX && AdbStartRun.startInProgress()) {
            delay(START_END_POLL_MS)
            waited += START_END_POLL_MS
        }
    }

    /** Whether this attempt opened the breaker: the watchdog gives up after it. */
    private fun recordAttempt(now: Long): Boolean {
        if (!breaker.record(now)) return false
        pendingRestart = false
        showGaveUpNotification()
        return true
    }

    override fun onCreate() {
        super.onCreate()
        isRunning.set(true)
        currentBreaker.set(breaker)
        current.set(this)
        sendWatchdogChangedBroadcast(applicationContext, true)
        Log.event(
            Watchdog(
                SERVICE_CREATED,
                seen = ShizukuStateMachine.get().logged(),
                decision = WATCHING,
            )
        )
        notificationManager.cancel(NOTIFICATION_ID_NOT_RUNNING)
        ShizukuStateMachine.addListener(stateListener)
        registerReceiver(screenOnReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))
        registerReceiver(shutdownReceiver, IntentFilter(Intent.ACTION_SHUTDOWN))
        syncRecoveryLoop(running = ShizukuStateMachine.isRunning())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START_NOW) {
            // The breaker stops the app retrying on its own, never the user.
            Log.event(Watchdog(NOTIFICATION_START, decision = BREAKER_RESET_AND_START))
            breaker.reset()
            ShizukuReceiverStarter.start(
                applicationContext,
                forceStart = true,
                userInitiated = true,
                trigger = WATCHDOG_NOTIFICATION,
            )
            syncRecoveryLoop(running = ShizukuStateMachine.isRunning())
            return START_STICKY
        }
        // Shizuku keeps Android's settings closed during a lockdown, so that somebody has to start it again.
        if (intent?.action == ACTION_STOP_SERVICE && !Lockdowns.isOn()) {
            // Not setWatchdog(), which would call stop() while stopSelf is already stopping; so the alarm is
            // cancelled here, or it would start the watchdog again.
            ShizukuSettings.getPreferences().edit { putBoolean(ShizukuSettings.Keys.KEY_WATCHDOG, false) }
            WatchdogAlarmReceiver.cancel(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }
        if (
            !tryStartForegroundSpecialUse(NOTIFICATION_ID_WATCHDOG, buildNotification()) {
                Log.event(WatchdogServiceEvent(START_REFUSED, ErrorClass.of(it)))
            }
        ) {
            return START_NOT_STICKY
        }
        if (endIfAsked(startId)) return START_NOT_STICKY
        // Android brings it back by itself, into a process that may learn of the stop only as it starts.
        if (!BackgroundPart.WATCHDOG.mayRunNow()) {
            val _ = stopSelfResult(startId)
            return START_NOT_STICKY
        }
        checkServerAndRestartIfDead(SERVICE_COMMAND)
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.coroutineContext.job.cancel()
        pendingRestart = false
        ShizukuStateMachine.removeListener(stateListener)
        val _ = runCatching { unregisterReceiver(screenOnReceiver) }
        val _ = runCatching { unregisterReceiver(shutdownReceiver) }
        isRunning.set(false)
        currentBreaker.set(null)
        current.set(null)
        sendWatchdogChangedBroadcast(applicationContext, false)
        // Not persisted here: a manual stop of Shizuku also lands here and is temporary.
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        // v2: channel settings are frozen once created, and the badge had to go for existing installs.
        val channelId = "shizuku_watchdog_v2"
        notificationManager.createChannelCompat(
            channelId,
            "Watchdog",
            NotificationManager.IMPORTANCE_NONE,
            showBadge = false,
        )
        val launchIntent =
            Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
        val stopIntent = Intent(this, WatchdogService::class.java).setAction(ACTION_STOP_SERVICE)
        val runningMethod = runningAsLabel()

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.watchdog_running))
            .apply { if (runningMethod != null) setContentText(runningMethod) }
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(pendingActivity(0, launchIntent))
            .addAction(R.drawable.ic_close_24, getString(R.string.turn_off), pendingService(1, stopIntent))
            .setOngoing(true)
            .build()
    }

    private fun mainActivityIntent() = pendingActivity(0, Intent(this, MainActivity::class.java))

    private fun showCrashNotification() {
        val nm = notificationManager
        nm.createCrashChannel()
        val learnMore =
            Intent(Intent.ACTION_VIEW)
                .setData(
                    "https://github.com/kasimeka/kirizuku/wiki/Troubleshooting#shizuku-keeps-stopping-randomly".toUri()
                )
        val disableIntent = SettingsPage.Notifications.NotificationChannel.buildIntent(applicationContext)
        val notification =
            NotificationCompat.Builder(this, CRASH_CHANNEL_ID)
                .setContentTitle(getString(R.string.watchdog_shizuku_crashed_title))
                .setContentText(getString(R.string.watchdog_shizuku_crashed_text) + runningAsSuffix())
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(pendingActivity(0, learnMore))
                .setAutoCancel(true)
                .addAction(
                    0,
                    getString(R.string.watchdog_shizuku_crashed_action_turn_off_alerts),
                    pendingActivity(0, disableIntent),
                )
                .build()
        nm.notify(NOTIFICATION_ID_CRASH, notification)
    }

    /** Only ever answers an outage the user was told about. */
    private fun showRecoveryNotification() {
        val nm = notificationManager
        nm.createCrashChannel()
        val notification =
            NotificationCompat.Builder(this, CRASH_CHANNEL_ID)
                .setContentTitle(getString(R.string.watchdog_shizuku_recovered_title))
                .setContentText(getString(R.string.watchdog_shizuku_recovered_text) + runningAsSuffix())
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(mainActivityIntent())
                .setAutoCancel(true)
                .build()
        nm.notify(NOTIFICATION_ID_RECOVERY, notification)
        nm.cancel(NOTIFICATION_ID_CRASH)
    }

    private fun showGaveUpNotification() {
        val nm = notificationManager
        nm.createStoppedChannel()
        val text =
            resources.getQuantityString(R.plurals.watchdog_given_up_text, BREAKER_MAX_ATTEMPTS, BREAKER_MAX_ATTEMPTS) +
                runningAsSuffix()
        val notification =
            NotificationCompat.Builder(this, STOPPED_CHANNEL_ID)
                .setContentTitle(getString(R.string.watchdog_given_up_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(mainActivityIntent())
                .setAutoCancel(true)
                .addAction(
                    0,
                    getString(R.string.start),
                    pendingService(2, Intent(this, WatchdogService::class.java).setAction(ACTION_START_NOW)),
                )
                .build()
        nm.notify(NOTIFICATION_ID_GAVE_UP, notification)
        // Replaces the crash notice for the same outage.
        nm.cancel(NOTIFICATION_ID_CRASH)
    }

    companion object {
        private const val BINDER_GRACE_MS = 3000L
        private const val IN_FLIGHT_GRACE_MS = 90_000L

        private const val START_END_POLL_MS = 1_000L

        /** The server takes 6-12 s to answer after the starter reports it started. */
        private const val SERVER_BOOT_GRACE_MS = 20_000L
        private const val RECOVERY_CHECK_MS = 15_000L

        /** Two restarts within this are the same outage. */
        private const val RESTART_COOLDOWN_MS = 15_000L

        /** Well past the longest restart with its checks: a claim nobody released. */
        private const val STALE_RESTART_MS = 2 * StartTransport.START_MS_MAX
        private const val RECOVERY_POLL_MS = 30_000L

        /** Failed starts inside [BREAKER_WINDOW_MS] that mean the start itself is broken; as in ReShizukuX. */
        internal const val BREAKER_MAX_ATTEMPTS = 5

        /** Fits that many of the slowest starts, with the poll between them; else it would never give up. #302 */
        internal const val BREAKER_WINDOW_MS = BREAKER_MAX_ATTEMPTS * (StartTransport.START_MS_MAX + RECOVERY_POLL_MS)

        private val NOTIFICATION_ID_WATCHDOG = NotificationId.WATCHDOG.value
        private val NOTIFICATION_ID_CRASH = NotificationId.CRASHED.value
        private val NOTIFICATION_ID_RECOVERY = NotificationId.RECOVERING.value
        private val NOTIFICATION_ID_GAVE_UP = NotificationId.GAVE_UP.value
        /** Posted by the alarm backstop when a revive was refused; cleared by [onCreate]. */
        val NOTIFICATION_ID_NOT_RUNNING = NotificationId.NOT_RUNNING.value
        const val CRASH_CHANNEL_ID = "crash_reports"

        /** For the watchdog no longer bringing the server back, which needs the user, unlike a crash it answered. */
        const val STOPPED_CHANNEL_ID = "watchdog_stopped"

        fun NotificationManager?.createStoppedChannel() =
            createChannelCompat(STOPPED_CHANNEL_ID, "Watchdog stopped", NotificationManager.IMPORTANCE_DEFAULT)

        internal fun NotificationManager?.createCrashChannel() =
            createChannelCompat(CRASH_CHANNEL_ID, "Crash Reports", NotificationManager.IMPORTANCE_NONE)

        private const val ACTION_WATCHDOG_CHANGED = "WATCHDOG_CHANGED"
        private const val ACTION_START_NOW = "ACTION_START_NOW"
        private const val ACTION_STOP_SERVICE = "ACTION_STOP_SERVICE"
        private const val EXTRA_WATCHDOG_STATUS = "status"

        private val isRunning = AtomicBoolean(false)
        private val current = AtomicReference<WatchdogService?>(null)

        /** A start out of the queue ends its wait for Wi-Fi; from then on the watchdog looks after the server again. */
        internal fun queuedStartBegan() {
            current.get()?.run {
                isQueuedForWifi = false
                syncRecoveryLoop(running = ShizukuStateMachine.isRunning())
            }
        }

        /** For a stop: a restart under way would start the server again when it fails. */
        internal fun callOffRestart() {
            current.get()?.run {
                isQueuedForWifi = false
                restartJob?.cancel(null)
            }
        }

        private val currentBreaker = AtomicReference<StartCircuitBreaker?>(null)

        /** For automation apps (MacroDroid, Tasker). */
        internal fun sendWatchdogChangedBroadcast(context: Context, enabled: Boolean) {
            val intent =
                Intent("${context.packageName}.$ACTION_WATCHDOG_CHANGED").apply {
                    putExtra(EXTRA_WATCHDOG_STATUS, if (enabled) 1 else 0)
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                }
            context.sendBroadcast(intent)
        }

        /** False after a stop, and when refused, which only the background alarm backstop (Android 12+) can act on. */
        @JvmStatic
        fun start(context: Context): Boolean {
            if (!BackgroundPart.WATCHDOG.mayRunNow()) return false
            return try {
                val started = context.startInFront(WatchdogService::class.java)
                // Null: the service is not direct-boot aware, so before the first unlock it is "not found".
                if (started == null) {
                    val what =
                        if (context.isUserUnlockedCompat()) WatchdogServiceWhat.NOT_FOUND
                        else WatchdogServiceWhat.NOT_FOUND_LOCKED
                    Log.event(WatchdogServiceEvent(what))
                }
                started != null
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException: ordinary for a background caller on Android 12+.
                Log.event(WatchdogServiceEvent(START_REFUSED, ErrorClass.of(e)))
                false
            } catch (e: SecurityException) {
                Log.event(WatchdogServiceEvent(START_REFUSED, ErrorClass.of(e)))
                false
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.endService(WatchdogService::class.java)
        }

        /** What they say of a server, and the start they offer, is over once it was stopped. */
        internal fun withdrawNotices(context: Context) {
            val nm = context.notificationManager
            listOf(
                    NOTIFICATION_ID_CRASH,
                    NOTIFICATION_ID_RECOVERY,
                    NOTIFICATION_ID_GAVE_UP,
                    NOTIFICATION_ID_NOT_RUNNING,
                )
                .forEach(nm::cancel)
        }

        fun isRunning(): Boolean = isRunning.get()

        /** Whether a server that is gone now will be started again, at once or later. */
        fun willRestart(): Boolean =
            currentBreaker.get()?.open == false &&
                !WatchdogGuard.isRootNotGiven() &&
                !WatchdogGuard.isShuttingDown() &&
                BackgroundPart.START.mayRunNow() &&
                ShizukuSettings.isWatchdogStartAllowed()
    }
}
