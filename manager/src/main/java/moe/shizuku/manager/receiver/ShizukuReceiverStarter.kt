package moe.shizuku.manager.receiver

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.WorkManager
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.CancelReason
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RequestDecision
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.log.StateMachineWhat
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartConfigPolicy
import moe.shizuku.manager.start.StartFailureKind
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.canWriteSecureSettings
import moe.shizuku.manager.start.needsWriteSecureSettingsFor
import moe.shizuku.manager.start.startMethodLabelRes
import moe.shizuku.manager.start.startMethodOf
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast
import moe.shizuku.manager.worker.AdbStartWorker

object ShizukuReceiverStarter {

    const val NOTIFICATION_ID = 1447
    internal const val CHANNEL_ID = "AdbStartWorker"

    enum class WorkerState {
        AWAITING_WIFI,
        AWAITING_RETRY,
        CONNECTING,
        WAITING_FOR_UNLOCK,
        REQUESTING_WIRELESS,
        WATCHING_UNTIL_UNLOCK,
        RUNNING,
        STOPPED,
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
        @ShizukuSettings.StartMethod startMethod: Int = ShizukuSettings.getStartMethod(),
        trigger: StartTrigger = StartTrigger.UNSPECIFIED,
        replaceInFlight: Boolean = false,
    ) = start(context, Request(forceStart, userInitiated, startMethod, trigger, replaceInFlight))

    private data class Request(
        val forceStart: Boolean,
        val userInitiated: Boolean,
        val startMethod: Int,
        val trigger: StartTrigger,
        val replaceInFlight: Boolean,
        val afterCancellingStartBeforeUnlock: Boolean = false,
    )

    private fun start(context: Context, request: Request) {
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
    }

    private fun decide(context: Context, request: Request, record: StartRequest, id: RecordId) {
        ShizukuSettings.setManuallyStopped(false)
        ShizukuSettings.setServerRanSinceBoot(true)

        // The binder, not this process's belief; and before anything is marked, so a joining request changes nothing.
        val inFlightAgeMs =
            AdbStartRun.inFlightAgeMs()
                ?: ShizukuStateMachine.startingAgeMs()?.takeIf { it < ShizukuStateMachine.STARTING_GRACE_MS }
        val decision =
            decideStart(
                binderAlive =
                    UserHandleCompat.myUserId() > 0 ||
                        ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING,
                forceStart = request.forceStart,
                replacesInFlight = request.userInitiated || request.replaceInFlight,
                startInFlight = inFlightAgeMs != null,
                unlock = unlockState(context, request.startMethod),
            )
        record.inFlightAgeMs = inFlightAgeMs
        record.decision =
            when (decision) {
                StartDecision.IGNORE_RUNNING -> RequestDecision.IGNORED_RUNNING
                StartDecision.JOIN_IN_FLIGHT -> RequestDecision.JOINED_IN_FLIGHT
                StartDecision.DEFER_UNTIL_UNLOCK -> RequestDecision.DEFERRED_UNTIL_UNLOCK
                StartDecision.START -> RequestDecision.STARTED
                StartDecision.START_LOCKED -> RequestDecision.STARTED_BEFORE_UNLOCK
            }
        when (decision) {
            StartDecision.IGNORE_RUNNING,
            StartDecision.JOIN_IN_FLIGHT,
            StartDecision.DEFER_UNTIL_UNLOCK -> Unit
            StartDecision.START -> startReplacing(context, request, record, id)
            StartDecision.START_LOCKED -> begin(context, request, lockedStart = true, record, id)
        }
    }

    /** Before the first unlock WorkManager's database is unreadable and touching it kills the process. */
    private fun unlockState(context: Context, startMethod: Int): UnlockState =
        when {
            context.isUserUnlockedCompat() -> UnlockState.UNLOCKED
            canStartBeforeUnlock(startMethod, tcpPortOpen = EnvironmentUtils.getAdbTcpPort() > 0) ->
                UnlockState.LOCKED_STARTABLE
            else -> UnlockState.LOCKED
        }

    /**
     * The foreground-service start is not queued work, so it is cancelled here, and the new start waits for it to end:
     * cancelling does not interrupt its blocking calls, and a second starter kills the first one's server.
     */
    private fun startReplacing(context: Context, request: Request, record: StartRequest, id: RecordId) {
        if (LockedBootStartService.isRunning()) {
            record.handling = RequestHandling.REPLACING_START_BEFORE_UNLOCK
            LockedBootStartService.cancelRun(CancelReason.REPLACED_BY_RESTART) {
                start(context, request.copy(replaceInFlight = false, afterCancellingStartBeforeUnlock = true))
            }
        } else {
            begin(context, request, lockedStart = false, record, id)
        }
    }

    private fun begin(context: Context, request: Request, lockedStart: Boolean, record: StartRequest, id: RecordId) {
        // The old server's death is ours, not a crash. Marked even when no server is visible (it may already be gone);
        // the mark's deadline bounds the cost to ignoring one real death within half a minute.
        if (request.forceStart) WatchdogGuard.expectDeath()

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
        if (!canStart(context, startMethod, record)) return

        val plan = networkPlan(request.userInitiated, startMethod)
        when {
            // Unattended starts wait instead: Wi-Fi routinely arrives seconds after boot, and the worker has the
            // constraint.
            request.userInitiated && plan.missingWifi -> {
                record.handling = RequestHandling.WIFI_REQUIRED
                StartStatusReporter.failed(
                    context.getString(R.string.start_failed_wifi_required),
                    StartFailureKind.WIFI,
                )
            }
            lockedStart -> startLocked(context, startMethod, plan, record, id)
            else -> enqueue(context, startMethod, plan, record, id)
        }
    }

    private fun canStart(context: Context, startMethod: Int, record: StartRequest): Boolean =
        when {
            context.needsWriteSecureSettingsFor(startMethod) && !context.canWriteSecureSettings() -> {
                record.handling = RequestHandling.SECURE_SETTINGS_MISSING
                StartStatusReporter.failed(
                    context.getString(R.string.start_failed_write_secure_settings, context.packageName),
                    StartFailureKind.SETTINGS,
                )
                showPermissionErrorNotification(context, startMethod)
                false
            }
            else -> true
        }

    private fun networkPlan(userInitiated: Boolean, startMethod: Int): NetworkPlan {
        // Asked as the worker asks it: Loopback and a kept TCP port need no network (#79).
        val overLoopback = startMethod == ShizukuSettings.StartMethod.LOOPBACK
        val wirelessStart = startMethod == ShizukuSettings.StartMethod.WIRELESS || overLoopback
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
                            method = StartConfigPolicy.TransportMethod.fromInt(startMethod),
                            tcpMode = ShizukuSettings.getTcpMode(),
                        )
                    )
                    .waitForWifi == StartConfigPolicy.Rule.ALLOWED

        return NetworkPlan(
            needsNetwork = needsNetwork,
            immediate = userInitiated || !waitsForWifi,
            hasWifi = EnvironmentUtils.isWifiConnected(),
            television = EnvironmentUtils.isTelevision(),
        )
    }

    private fun startLocked(context: Context, startMethod: Int, plan: NetworkPlan, record: StartRequest, id: RecordId) {
        // The service makes one attempt with no network constraint; the unlock's queued work waits instead.
        record.handling =
            when {
                plan.waitsForNetwork && plan.missingWifi -> RequestHandling.LEFT_FOR_UNLOCK_NEEDS_WIFI
                LockedBootStartService.start(context, startMethod, record.trigger, id) ->
                    RequestHandling.BEFORE_UNLOCK_SERVICE
                else -> RequestHandling.BEFORE_UNLOCK_SERVICE_REFUSED
            }
        if (record.handling != RequestHandling.BEFORE_UNLOCK_SERVICE) StartStatusReporter.clear()
    }

    private fun enqueue(context: Context, startMethod: Int, plan: NetworkPlan, record: StartRequest, id: RecordId) {
        val refused = AdbStartWorker.enqueue(context, startMethod, plan.immediate, record, id)
        record.handling =
            refused ?: if (plan.waitsForNetwork) RequestHandling.QUEUED_WAITING_FOR_WIFI else RequestHandling.QUEUED
        if (refused == null) {
            updateNotification(
                context,
                if (plan.waitsForNetwork) WorkerState.AWAITING_WIFI else WorkerState.RUNNING,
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
            runCatching {
                    WorkManager.getInstance(context).cancelUniqueWork(AdbStartWorker.UNIQUE_WORK_NAME)
                }
                .onFailure {
                    Log.event(StateMachineEvent(StateMachineWhat.QUEUED_START_DROP_FAILED, error = ErrorClass.of(it)))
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

    fun buildNotification(
        context: Context,
        msg: String?,
        @ShizukuSettings.StartMethod startMethod: Int,
    ): Notification {
        startChannel(context)
        val attemptNow =
            Intent(context, NotifAttemptReceiver::class.java).putExtra(AppConstants.EXTRA_START_METHOD, startMethod)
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
            .setDeleteIntent(context.pendingBroadcast(0, Intent(context, NotifRestoreReceiver::class.java)))
            .setContentIntent(context.pendingActivity(0, SettingsPage.InternetPanel.buildIntent(context)))
            .build()
    }

    fun updateNotification(
        context: Context,
        state: WorkerState,
        @ShizukuSettings.StartMethod startMethod: Int = ShizukuSettings.getStartMethod(),
    ) {
        if (state == WorkerState.STOPPED) return
        val msgId =
            when (state) {
                WorkerState.AWAITING_WIFI -> R.string.wadb_notification_wifi_required
                WorkerState.AWAITING_RETRY -> R.string.wadb_notification_retry
                WorkerState.CONNECTING -> R.string.wadb_notification_connecting
                WorkerState.WAITING_FOR_UNLOCK -> R.string.wadb_notification_waiting_for_unlock
                WorkerState.REQUESTING_WIRELESS -> R.string.wadb_notification_forcing_wireless
                WorkerState.WATCHING_UNTIL_UNLOCK -> R.string.wadb_notification_watching_until_unlock
                else -> null
            }
        val msg = if (msgId != null) context.getString(msgId) else null
        context.notificationManager.notify(NOTIFICATION_ID, buildNotification(context, msg, startMethod))
    }

    private fun showPermissionErrorNotification(
        context: Context,
        @ShizukuSettings.StartMethod startMethod: Int,
    ) {
        val nm = startChannel(context)

        val webpageIntent =
            Intent(
                Intent.ACTION_VIEW,
                "https://github.com/kasimeka/kirizuku/wiki/Troubleshooting#shizuku-isnt-starting-on-boot".toUri(),
            )
        val pendingWebpageIntent =
            PendingIntent.getActivity(
                context,
                0,
                webpageIntent,
                PendingIntent.FLAG_IMMUTABLE,
            )

        val msg =
            context.getString(R.string.wadb_permission_error_notification_content) +
                " · " +
                context.getString(startMethodLabelRes(startMethod))

        val notification =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.wadb_permission_error_notification_title))
                .setContentText(msg)
                .setSilent(true)
                .setContentIntent(pendingWebpageIntent)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .build()

        nm.notify(NOTIFICATION_ID, notification)
    }
}
