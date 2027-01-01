package moe.shizuku.manager.receiver

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartConfigPolicy
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.developerOptions
import moe.shizuku.manager.start.method
import moe.shizuku.manager.start.startMethodLabelRes
import moe.shizuku.manager.start.startMethodOf
import moe.shizuku.manager.stop.Background
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.STARTING_GRACE_MS
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast
import moe.shizuku.manager.worker.AdbStartWorker
import rikka.shizuku.Shizuku

object ShizukuReceiverStarter {

    val NOTIFICATION_ID = NotificationId.STARTING.value
    internal const val CHANNEL_ID = "AdbStartWorker"

    enum class WorkerState {
        AWAITING_WIFI,
        AWAITING_RETRY,
        CONNECTING,
        WAITING_FOR_UNLOCK,
        REQUESTING_WIRELESS,
        TURN_ON_WIRELESS_DEBUGGING,
        WATCHING_UNTIL_UNLOCK,
        RUNNING,
        STOPPED;

        /** Whether a notification of this, swiped away, still says what goes on: some wait with no start running. */
        fun stillStands(isStartRunning: Boolean): Boolean =
            when (this) {
                AWAITING_WIFI,
                AWAITING_RETRY,
                WATCHING_UNTIL_UNLOCK -> true
                CONNECTING,
                WAITING_FOR_UNLOCK,
                REQUESTING_WIRELESS,
                TURN_ON_WIRELESS_DEBUGGING,
                RUNNING -> isStartRunning
                STOPPED -> false
            }
    }

    /**
     * Every entry point starts here. [userInitiated] (a tap, nothing else) fails a wireless start without Wi-Fi at
     * once; others wait for the network. A request joins one in flight unless tapped or [replaceInFlight]; see
     * [decideStart].
     */
    @Suppress("LongParameterList") // Each entry point names only the options it sets; the defaults do the rest.
    fun start(
        context: Context,
        forceStart: Boolean = false,
        userInitiated: Boolean = false,
        startMethod: ShizukuSettings.StartMethod? = null,
        trigger: StartTrigger = UNSPECIFIED,
        replaceInFlight: Boolean = false,
    ): RequestHandling? {
        val method = startMethod ?: trigger.method(ShizukuSettings.getLastServer(), ShizukuSettings.getStartMethod())
        return start(context, Request(forceStart, userInitiated, method, trigger, replaceInFlight))
    }

    private data class Request(
        val forceStart: Boolean,
        val userInitiated: Boolean,
        val startMethod: ShizukuSettings.StartMethod,
        val trigger: StartTrigger,
        val replaceInFlight: Boolean,
        val afterCancellingStartBeforeUnlock: Boolean = false,
    )

    /** What became of the request; null for one that was not needed. */
    private fun start(context: Context, request: Request): RequestHandling? {
        val record =
            StartRequest(
                trigger = request.trigger,
                method = startMethodOf(request.startMethod),
                forced = request.forceStart,
                userInitiated = request.userInitiated,
                replacesInFlight = request.userInitiated || request.replaceInFlight,
                afterCancellingStartBeforeUnlock = request.afterCancellingStartBeforeUnlock,
            )
        Log.work(record) { id -> decide(context, request, record, id) }
        return record.handling
    }

    private fun decide(context: Context, request: Request, record: StartRequest, id: RecordId) {
        // Whoever asks by itself looked at the mark first; a stop may have come in between, and may still come.
        val isUsers = request.userInitiated || request.trigger.isUsers
        val endsStop = endsStop(isUsers, request.afterCancellingStartBeforeUnlock)
        if (endsStop) Background.startWanted(context.applicationContext)
        else if (!BackgroundPart.START.mayRunNow()) {
            record.decision = STAYS_STOPPED
            return
        }
        if (
            request.startMethod == ROOT &&
                !mayAskForRoot(isUsers, request.trigger.followsUnlock, WatchdogGuard.isRootNotGiven())
        ) {
            record.decision = ROOT_NOT_GIVEN
            return
        }
        ShizukuSettings.noteStartWantedSinceBoot()

        // The binder, not this process's belief; and before anything is marked, so a joining request changes nothing.
        val inFlightAgeMs =
            AdbStartRun.inFlightAgeMs() ?: ShizukuStateMachine.startingAgeMs()?.takeIf { it < STARTING_GRACE_MS }
        val decision =
            decideStart(
                binderAlive =
                    isServed(
                        isRunning = ShizukuStateMachine.update() == RUNNING,
                        isUsers = isUsers,
                        isMainUser = UserHandleCompat.myUserId() == 0,
                    ),
                forceStart = request.forceStart,
                replacesInFlight = request.userInitiated || request.replaceInFlight,
                startInFlight = inFlightAgeMs != null,
                unlock = unlockState(context, request.startMethod),
            )
        record.inFlightAgeMs = inFlightAgeMs
        record.decision =
            when (decision) {
                IGNORE_RUNNING -> IGNORED_RUNNING
                JOIN_IN_FLIGHT -> JOINED_IN_FLIGHT
                DEFER_UNTIL_UNLOCK -> DEFERRED_UNTIL_UNLOCK
                START -> STARTED
                START_LOCKED -> STARTED_BEFORE_UNLOCK
            }
        when (decision) {
            IGNORE_RUNNING,
            JOIN_IN_FLIGHT,
            DEFER_UNTIL_UNLOCK -> Unit
            START -> startReplacing(context, request, record, id)
            START_LOCKED -> begin(context, request, lockedStart = true, record, id)
        }
    }

    /** Before the first unlock WorkManager's database is unreadable and touching it kills the process. */
    private fun unlockState(context: Context, startMethod: ShizukuSettings.StartMethod): UnlockState =
        when {
            context.isUserUnlockedCompat() -> UNLOCKED
            canStartBeforeUnlock(startMethod, tcpPortOpen = EnvironmentUtils.getAdbTcpPort() > 0) -> LOCKED_STARTABLE
            else -> LOCKED
        }

    /**
     * The foreground-service start is not queued work, so it is cancelled here, and the new start waits for it to end:
     * cancelling does not interrupt its blocking calls, and a second starter kills the first one's server.
     */
    private fun startReplacing(context: Context, request: Request, record: StartRequest, id: RecordId) {
        if (LockedBootStartService.isRunning()) {
            record.handling = REPLACING_START_BEFORE_UNLOCK
            LockedBootStartService.cancelRun(REPLACED_BY_RESTART) {
                val _ = start(context, request.copy(replaceInFlight = false, afterCancellingStartBeforeUnlock = true))
            }
        } else {
            begin(context, request, lockedStart = false, record, id)
        }
    }

    private fun begin(context: Context, request: Request, lockedStart: Boolean, record: StartRequest, id: RecordId) {
        // The old server's death is ours, not a crash: marked when there is one to replace. The watchdog's own restart
        // after a death has none, and its mark swallowed the new server's next real death.
        if (request.forceStart && WatchdogGuard.replacesServer(ShizukuStateMachine.get(), Shizuku.pingBinder())) {
            WatchdogGuard.expectDeath()
        }

        if (request.userInitiated || request.trigger.isUsers) WatchdogGuard.startWanted()
        StartStatusReporter.starting()
        adbStart(context, request, lockedStart, record, id)
    }

    private class NetworkPlan(
        val needsNetwork: Boolean,
        val immediate: Boolean,
        val hasWifi: Boolean,
        val television: Boolean,
    ) {
        /** A TV has wired networking, so it is never missing Wi-Fi. */
        val missingWifi: Boolean
            get() = needsNetwork && !hasWifi && !television

        val waitsForNetwork: Boolean
            get() = needsNetwork && !immediate
    }

    private fun adbStart(context: Context, request: Request, lockedStart: Boolean, record: StartRequest, id: RecordId) {
        val startMethod = request.startMethod
        val plan = networkPlan(request.userInitiated, startMethod)
        when {
            // Unattended starts wait instead: Wi-Fi routinely arrives seconds after boot, and the worker has the
            // constraint.
            request.userInitiated && plan.missingWifi -> {
                record.handling = WIFI_REQUIRED
                StartStatusReporter.failed(
                    context.getString(R.string.start_failed_wifi_required),
                    WIFI,
                )
            }
            lockedStart -> startLocked(context, startMethod, plan, record, id)
            else -> enqueue(context, startMethod, plan, record, id)
        }
    }

    private fun networkPlan(userInitiated: Boolean, startMethod: ShizukuSettings.StartMethod): NetworkPlan {
        // Asked as the worker asks it: Loopback and a kept TCP port need no network (#79).
        val overLoopback = startMethod == LOOPBACK
        val wirelessStart = startMethod == WIRELESS || overLoopback
        val needsNetwork =
            wirelessStart &&
                StartTransport.wifiRequired(
                    EnvironmentUtils.getAdbTcpPort(),
                    ShizukuSettings.getTcpMode(),
                    overLoopback,
                )

        val waitsForWifi =
            ShizukuSettings.getWaitForWifi() &&
                StartConfigPolicy.evaluate(
                        StartConfigPolicy.Config(
                            method = StartConfigPolicy.TransportMethod.of(startMethod),
                            tcpMode = ShizukuSettings.getTcpMode(),
                        )
                    )
                    .waitForWifi == ALLOWED

        return NetworkPlan(
            needsNetwork = needsNetwork,
            immediate = userInitiated || !waitsForWifi,
            hasWifi = EnvironmentUtils.isWifiConnected(),
            television = EnvironmentUtils.isTelevision(),
        )
    }

    /** Whether the user will need Wi-Fi to start Shizuku again. */
    internal fun nextStartNeedsWifi(): Boolean =
        StartTransport.nextStartNeedsWifi(
            ShizukuSettings.getStartMethod(),
            EnvironmentUtils.getAdbTcpPort(),
            ShizukuSettings.getTcpMode(),
            EnvironmentUtils.isTelevision(),
        )

    /** As [nextStartNeedsWifi], once a restart has closed every TCP port but one that is kept open. */
    internal fun startAfterRestartNeedsWifi(method: ShizukuSettings.StartMethod = ShizukuSettings.getStartMethod()) =
        StartTransport.nextStartNeedsWifi(
            method,
            if (ShizukuSettings.getPersistAdbPort()) ShizukuSettings.getTcpPort() else -1,
            ShizukuSettings.getTcpMode(),
            EnvironmentUtils.isTelevision(),
        )

    private fun startLocked(
        context: Context,
        startMethod: ShizukuSettings.StartMethod,
        plan: NetworkPlan,
        record: StartRequest,
        id: RecordId,
    ) {
        // The service makes one attempt with no network constraint; the unlock's queued work waits instead.
        record.handling =
            when {
                plan.waitsForNetwork && plan.missingWifi -> LEFT_FOR_UNLOCK_NEEDS_WIFI
                LockedBootStartService.start(context, startMethod, record.trigger, id) -> BEFORE_UNLOCK_SERVICE
                else -> BEFORE_UNLOCK_SERVICE_REFUSED
            }
        if (record.handling != BEFORE_UNLOCK_SERVICE) StartStatusReporter.clear()
    }

    private fun enqueue(
        context: Context,
        startMethod: ShizukuSettings.StartMethod,
        plan: NetworkPlan,
        record: StartRequest,
        id: RecordId,
    ) {
        val refused = AdbStartWorker.enqueue(context, startMethod, plan.immediate, record, id)
        record.handling = refused ?: if (plan.waitsForNetwork) QUEUED_WAITING_FOR_WIFI else QUEUED
        if (refused == null) {
            updateNotification(
                context,
                if (plan.waitsForNetwork) AWAITING_WIFI else RUNNING,
            )
        } else {
            StartStatusReporter.failed(context.getString(R.string.start_failed))
        }
    }

    /**
     * On every RUNNING: a server that came another way (e.g. from a computer) leaves queued work waiting for Wi-Fi that
     * would start a second one. A worker in flight is left alone: it brought this server up and still has work after.
     */
    fun onServerRunning(context: Context) {
        if (AdbStartRun.inFlight) return
        if (context.isUserUnlockedCompat() && context.ensureWorkManager()) {
            AdbStartWorker.cancel(context).onFailure {
                Log.event(StateMachineEvent(QUEUED_START_DROP_FAILED, error = ErrorClass.of(it)))
            }
        }
        context.notificationManager.cancel(NOTIFICATION_ID)
    }

    /** The start notifications' channel, created if needed. */
    internal fun startChannel(context: Context): NotificationManager =
        context.notificationManager.also {
            it.createChannelCompat(
                CHANNEL_ID,
                context.getString(R.string.wadb_notification_title),
                NotificationManager.IMPORTANCE_LOW,
            )
        }

    private fun buildNotification(
        context: Context,
        msg: String?,
        startMethod: ShizukuSettings.StartMethod,
        state: WorkerState,
        /** Where a tap leads. */
        opens: Intent = SettingsPage.InternetPanel.buildIntent(context),
    ): Notification {
        startChannel(context)
        val attemptNow =
            Intent(context, NotifAttemptReceiver::class.java)
                .putExtra(AppConstants.EXTRA_START_METHOD, startMethod.stored)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentText(listOfNotNull(context.getString(startMethodLabelRes(startMethod)), msg).joinToString(" · "))
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(context.getString(R.string.wadb_notification_title))
            .setOngoing(true)
            .setSilent(true)
            .addAction(
                R.drawable.ic_server_restart,
                context.getString(R.string.retry),
                context.pendingBroadcast(0, attemptNow),
            )
            .addAction(
                R.drawable.ic_close_24,
                context.getString(android.R.string.cancel),
                context.pendingBroadcast(0, Intent(context, NotifCancelReceiver::class.java)),
            )
            .setDeleteIntent(context.pendingBroadcast(0, NotifRestoreReceiver.intent(context, state, startMethod)))
            .setContentIntent(context.pendingActivity(0, opens))
            .build()
    }

    /** The app itself while Developer options are off, as Android then opens nothing and the card on Home says why. */
    private fun wirelessDebuggingPage(context: Context): Intent =
        if (developerOptions() == THERE) {
            SettingsPage.Developer.HighlightWirelessDebugging.buildIntent(context)
        } else {
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun updateNotification(
        context: Context,
        state: WorkerState,
        startMethod: ShizukuSettings.StartMethod = ShizukuSettings.getStartMethod(),
    ) {
        if (state == STOPPED) return
        context.notificationManager.notify(NOTIFICATION_ID, progressNotification(context, state, startMethod))
    }

    fun progressNotification(
        context: Context,
        state: WorkerState,
        startMethod: ShizukuSettings.StartMethod,
    ): Notification {
        val message =
            when (state) {
                AWAITING_WIFI -> R.string.wadb_notification_wifi_required
                AWAITING_RETRY -> R.string.wadb_notification_retry
                CONNECTING -> R.string.wadb_notification_connecting
                WAITING_FOR_UNLOCK -> R.string.wadb_notification_waiting_for_unlock
                TURN_ON_WIRELESS_DEBUGGING -> R.string.start_waits_for_wireless_debugging
                REQUESTING_WIRELESS -> R.string.wadb_notification_forcing_wireless
                WATCHING_UNTIL_UNLOCK -> R.string.wadb_notification_watching_until_unlock
                RUNNING,
                STOPPED -> null
            }?.let(context::getString)
        return if (state == TURN_ON_WIRELESS_DEBUGGING) {
            buildNotification(context, message, startMethod, state, opens = wirelessDebuggingPage(context))
        } else {
            buildNotification(context, message, startMethod, state)
        }
    }
}
