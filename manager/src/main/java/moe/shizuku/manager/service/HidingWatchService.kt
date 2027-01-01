package moe.shizuku.manager.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.log.WatchCause
import moe.shizuku.manager.manage.Deadline
import moe.shizuku.manager.manage.ElapsedMs
import moe.shizuku.manager.manage.GraceState
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingActivityWatcher
import moe.shizuku.manager.manage.HidingCloses
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.manage.HidingGrace
import moe.shizuku.manager.manage.HidingGraceSettings
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.HidingWatchCore
import moe.shizuku.manager.manage.HoldNotice
import moe.shizuku.manager.manage.RotationLock
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.receiver.HidingRestoreReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.toolbox.ForegroundHold
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.labelOf
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/**
 * Holds the hiding lists while their app is in front and through its grace, and forced rotation and the Toolbox slices'
 * holds (force dark) for exactly as long as their app is in front. A foreground service, because a process killed
 * between polls would leave the device hidden. With the activity hook attached, a listed app starting or leaving the
 * front wakes it; without it, it polls, and one filtered dumpsys is ~20 ms.
 */
class HidingWatchService : Service() {

    companion object {
        private const val CHANNEL_ID = "hiding"
        /** The service's ongoing "watching" and "hidden" notices: created off, so they show only if turned on. */
        private const val STATUS_CHANNEL_ID = "hiding_status"
        private val NOTIFICATION_ID = NotificationId.HIDING.value
        private val HOLD_NOTIFICATION_ID = NotificationId.HIDING_HOLDS.value

        private const val RESTORE_NOW_REQUEST = 2
        private const val ADD_MINUTE_REQUEST = 3
        private const val DEADLINE_REQUEST = 4

        private const val POLL_MS = 1200L

        private const val IDLE_MS = 1500L

        /** Starts or stops (restoring everything) the watch after a list changes. Runs shell commands: not on main. */
        fun refresh(context: Context) {
            if (!isArmed()) {
                Hiding.restoreAll(LISTS_CHANGED)
                // The extensions' own storage is closed before the first unlock.
                if (context.isUserUnlockedCompat()) {
                    holds().forEach { it.restore() }
                    RotationLock.restore()
                }
                context.endService(HidingWatchService::class.java)
                // Its offer to go on would do nothing.
                context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                return
            }

            runCatching { context.startInFront(HidingWatchService::class.java) }
                .onFailure {
                    Log.event(HidingEvent(WATCH_START_FAILED, error = ErrorClass.of(it)))
                }
            wake()
        }

        internal fun holds(): List<ForegroundHold> = ExtensionHost.foregroundHolds()

        fun isArmed(): Boolean = BackgroundPart.HIDING_WATCH.mayRunNow() && (HidingLists.hasWorkToDo() || hasAuxWork())

        /**
         * For a stop, once [BackgroundPart.HIDING_WATCH] may not run: ends the watch and puts everything back. Returns
         * what would not go back.
         */
        internal fun endAndRestore(context: Context): Set<Signal> {
            // The watch's own last pass, so that none is under way that hides again.
            if (running.get()) passNow(context)
            refresh(context)
            return Hiding.unrestored()
        }

        internal fun rotationHasWork(): Boolean = AppManager.isOn() && RotationOverride.hasForceWork()

        internal fun hasAuxWork(): Boolean = holds().any { it.hasWork() } || rotationHasWork()

        /** Not direct-boot aware, so before the first unlock the platform does not find it; the unlock calls again. */
        fun startIfArmed(context: Context, cause: WatchCause) {
            if (!context.isUserUnlockedCompat() || !isArmed()) return
            val app = context.applicationContext
            thread(name = "hiding-watch-start") {
                Log.event(HidingEvent(WATCH_STARTING, cause = cause))
                refresh(app)
            }
        }

        fun isRunning(): Boolean = running.get()

        /**
         * A start now would write the held debugging toggle back on. Includes a hide-then-open's hold, which hides from
         * the launch activity before any pass of this watch has set [hidingFor].
         */
        fun holding(): Boolean = hidingFor.get().isNotEmpty() || HidingOpening.pendingOpening() != null

        /** A start with Root writes no toggle. */
        fun holdsBackStart(method: ShizukuSettings.StartMethod): Boolean = method != ROOT && holding()

        private val hidingFor = AtomicReference<Set<UserPackage>>(emptySet())

        private val running = AtomicBoolean(false)

        private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

        /** Counts finished passes, so a caller can wait for the one its wake asked for. */
        private val passes = MutableStateFlow(0L)

        fun wake() {
            wakeSignal.trySend(Unit)
        }

        /**
         * Runs a pass now and waits for it, for a caller that holds the phone awake only while it runs: a broadcast,
         * such as a hold's alarm with the screen off. Off the main thread.
         */
        fun passNow(context: Context) {
            if (!running.get()) {
                refresh(context)
                return
            }
            val before = passes.value
            wake()
            runBlocking { withTimeoutOrNull(PASS_WAIT_MS) { passes.first { it > before } } }
        }

        /** Within the ten seconds a broadcast is given. */
        private const val PASS_WAIT_MS = 8_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Once for each time that it is gone; a start that fails has retries of its own. */
    private var hasAskedForServer = false

    /**
     * Restarted once per launch, not on a cooldown: the relaunch comes straight back to the front. Cleared when another
     * app is in front, not when nothing is hidden (a failed hide would then restart it every pass).
     */
    private var restartedFor: UserPackage? = null

    private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    /** Some things are hidden and watched through the server only. */
    private val onServerChange: (ShizukuStateMachine.State) -> Unit = { wake() }

    override fun onCreate() {
        super.onCreate()
        running.set(true)
        channel()

        scope.launch { HidingGrants.ensureQuietly() }
        ShizukuStateMachine.addListener(onServerChange)

        val first = if (HidingLists.isPaused()) WatchNotice.Paused else WatchNotice.Watching
        if (
            !tryStartForegroundSpecialUse(NOTIFICATION_ID, notification(first)) {
                Log.event(HidingEvent(WATCH_START_FAILED, error = ErrorClass.of(it)))
            }
        ) {
            return
        }

        scope.launch { watch() }
    }

    /** Sticky: the watch is the only thing that knows the settings are hidden. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        if (endIfAsked(startId)) START_NOT_STICKY else START_STICKY

    override fun onDestroy() {
        running.set(false)
        ShizukuStateMachine.removeListener(onServerChange)
        hidingFor.set(emptySet())
        showHolds(GraceState.EMPTY)
        val _ = runCatching { HidingActivityWatcher.detach() }
        // Device-wide; without a shell restore keeps its saved base for the next watch.
        val _ =
            thread(name = "rotation-restore") {
                val _ = runCatching { RotationLock.restore() }
            }
        scope.cancel()
        super.onDestroy()
    }

    private sealed interface Next {
        data object Stop : Next

        /** Not woken early. */
        data class Sleep(val ms: Long) : Next

        /** Or until woken. */
        data class Wait(val delay: HidingWatchCore.WatchDelay) : Next
    }

    private suspend fun watch() {
        while (scope.isActive) {
            val next = pass()
            passes.update { it + 1 }
            when (next) {
                Stop -> return
                is Sleep -> delay(next.ms)
                is Wait ->
                    when (val delay = next.delay) {
                        WaitForEvent -> wakeSignal.receive()
                        is PollAfter -> withTimeoutOrNull(delay.delayMs) { wakeSignal.receive() }
                    }
            }
        }
    }

    private fun pass(): Next {
        if (!isArmed()) return disarm()
        val restoreTrigger =
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = false,
                accessibilityHidden = Hiding.isHeld(ACCESSIBILITY),
                hasUsageAccess = HidingForeground.hasUsageAccess(),
                hasShell = Hiding.shellAvailable(),
            ) ?: return stopUnavailable()

        val listedNow = if (HidingLists.isPaused()) emptySet() else Hiding.activeListedPackages()
        HidingActivityWatcher.sync(listedNow) { wake() }

        // Rotation and force dark apply whether or not hiding is paused.
        val foreground =
            runCatching { HidingForeground.foreground() }.onFailure { note(FOREGROUND_READ_FAILED, it) }.getOrNull()
        holdRotationAndDark(foreground?.packageName)

        return if (HidingLists.isPaused()) pausedPass() else activePass(foreground, restoreTrigger)
    }

    private fun disarm(): Next {
        hidingFor.set(emptySet())
        HidingActivityWatcher.detach()
        Hiding.restoreAll(DISARMED)
        showHolds(GraceState.EMPTY)
        holds().forEach { it.restore() }
        RotationLock.restore()
        stopSelf()
        return Stop
    }

    private fun stopUnavailable(): Next {
        HidingActivityWatcher.detach()
        Hiding.restoreAll(UNAVAILABLE)
        showHolds(GraceState.EMPTY)
        RotationLock.restore()
        notify(notification(WatchNotice.Stopped))
        stopSelf()
        return Stop
    }

    private fun holdRotationAndDark(foreground: String?) {
        runCatching {
                if (rotationHasWork()) RotationLock.applyFor(foreground) else RotationLock.restore()
            }
            .onFailure { note(ROTATION_PASS_FAILED, it) }

        holds().forEach { hold ->
            runCatching { if (hold.hasWork()) hold.applyFor(foreground) else hold.restore() }
                .onFailure { note(hold.passFailed, it) }
        }
    }

    private fun note(what: HidingWhat, error: Throwable) = Log.event(HidingEvent(what, error = ErrorClass.of(error)))

    private fun pausedPass(): Next {
        if (!paused) {
            hidingFor.set(emptySet())
            Hiding.restoreAll(PAUSED)
            showHolds(GraceState.EMPTY)
            notify(notification(WatchNotice.Paused))
            paused = true
        }
        return Next.Wait(if (hasAuxWork()) HidingWatchCore.WatchDelay.PollAfter(IDLE_MS) else WaitForEvent)
    }

    private fun activePass(foreground: UserPackage?, restoreTrigger: HidingWatchCore.RestoreTrigger): Next {
        paused = false

        val restartTarget = restartTarget(foreground)
        if (restartTarget != null) {
            // Before the attempt: a failed force-stop would otherwise be retried every pass.
            restartedFor = restartTarget
            if (runCatching { HidingOpening.restartForLaunch(restartTarget) }.getOrDefault(false)) {
                Log.event(HidingEvent(RESTARTED_TO_READ_HIDDEN, app = PackageName(restartTarget.packageName)))
            }
            return Next.Sleep(POLL_MS)
        }

        val reconciled = runCatching { Hiding.reconcile() }.onFailure { note(PASS_FAILED, it) }.getOrNull()
        val hiding = reconciled?.hidingFor.orEmpty()
        hidingFor.set(hiding)
        showHolds(reconciled?.grace?.state ?: GraceState.EMPTY)

        restartedFor = HidingOpening.restartMarkerAfter(restartedFor, foreground, UserPackage.own(packageName))
        // A close ends the session even while the app is still named in front.
        HidingCloses.takeUserClose()?.let { closed ->
            if (restartedFor == closed.first) restartedFor = null
        }

        notify(notification(if (hiding.isNotEmpty()) WatchNotice.Hidden else WatchNotice.Watching))
        askForTheServerBack(hiding.isNotEmpty())

        val watch =
            if (
                !hasAuxWork() &&
                    HidingWatchCore.canWaitForServer(
                        hasShell = Hiding.shellAvailable(),
                        listed = Signal.entries.filterTo(mutableSetOf()) { HidingLists.appsFor(it).isNotEmpty() },
                        isAnyHeld = Hiding.isAnyHeld(),
                        hasPassed = reconciled != null,
                    )
            )
                WaitForEvent
            else
                HidingWatchCore.nextWatchDelay(
                    // Only the app in front is watched for leaving; a hold waits for its deadline, not a poll.
                    holding = reconciled?.front in hiding || HidingOpening.pendingOpening() != null,
                    hook = HidingActivityWatcher.hook(),
                    hasAuxWork = hasAuxWork(),
                    trigger = restoreTrigger,
                )
        // An app that was opened and left before it was seen in front gives no other sign.
        val opening = HidingOpening.pendingOpeningLeftMs()?.let(HidingWatchCore.WatchDelay::PollAfter) ?: WaitForEvent
        val grace = reconciled?.grace?.next ?: WaitForEvent
        return Next.Wait(HidingWatchCore.earliest(HidingWatchCore.earliest(watch, opening), grace))
    }

    /**
     * The one countdown notification, and the one alarm at the earliest deadline. The alarm is exact and allowed while
     * idle and wakes the phone: the coroutine's wait stops with the CPU when the screen is off, and an inexact or
     * windowed alarm may come minutes after the hold should have ended. Without the exact-alarm grant it falls back to
     * the inexact one, which may come late.
     */
    @Synchronized
    private fun showHolds(state: GraceState) {
        armAlarm(HidingGrace.wakeAt(state))

        val notice = HidingGrace.notice(state)?.takeIf { HidingGraceSettings.isNotificationOn() }
        if (notice == shownNotice) return
        val before = shownNotice
        shownNotice = notice
        HidingGrace.extendedTo(before, notice)?.let { end ->
            val until = getString(R.string.hiding_hold_extended, clockTime(end))
            mainHandler.post { Toast.makeText(this, until, Toast.LENGTH_SHORT).show() }
        }
        if (notice == null) {
            val _ = runCatching { notificationManager.cancel(HOLD_NOTIFICATION_ID) }
        } else {
            notify(HOLD_NOTIFICATION_ID, holdNotification(notice))
        }
    }

    private var shownNotice: HoldNotice? = null

    private var alarmAt: Deadline? = null

    private fun armAlarm(at: Deadline?) {
        if (at == alarmAt) return
        alarmAt = at
        val manager = getSystemService(AlarmManager::class.java) ?: return
        val pending = broadcast(Hiding.ACTION_HOLD_DEADLINE, DEADLINE_REQUEST)
        runCatching {
                when {
                    at == null -> manager.cancel(pending)
                    canSetExact(manager) ->
                        manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at.elapsedMs, pending)
                    else -> manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at.elapsedMs, pending)
                }
            }
            .onFailure { note(HOLD_ALARM_FAILED, it) }
    }

    private fun canSetExact(manager: AlarmManager) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun remainingMs(end: Deadline): Long =
        end.millisAfter(ElapsedMs(SystemClock.elapsedRealtime())).coerceAtLeast(0L)

    private fun clockTime(end: Deadline): String =
        DateFormat.getTimeFormat(this).format(Date(System.currentTimeMillis() + remainingMs(end)))

    private fun holdNotification(notice: HoldNotice): Notification {
        val remaining = remainingMs(notice.endsAt)
        val names = notice.apps.joinToString(", ") { app -> labelOf(app) }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.hiding_hold_notification_title))
            .setContentText(getString(R.string.hiding_hold_notification_text, names, clockTime(notice.endsAt)))
            .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
            .setWhen(System.currentTimeMillis() + remaining)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setTimeoutAfter(remaining)
            .setOnlyAlertOnce(true)
            .addAction(
                0,
                getString(R.string.hiding_restore_now),
                broadcast(Hiding.ACTION_RESTORE_HOLDS, RESTORE_NOW_REQUEST),
            )
            .addAction(
                0,
                getString(R.string.hiding_add_minute),
                broadcast(Hiding.ACTION_ADD_MINUTE, ADD_MINUTE_REQUEST),
            )
            .build()
    }

    /**
     * A listed app that came to the front has already read the settings; only a new process reads the hidden ones.
     * Asked before the pass hides anything: hiding Shizuku's transport kills the shell the restart needs. A held app
     * coming back was hidden for all along, so it is not restarted.
     */
    private fun restartTarget(foreground: UserPackage?): UserPackage? = foreground?.takeIf {
        it != restartedFor &&
            it !in hidingFor.get() &&
            HidingOpening.isRestartOnOpenEnabled() &&
            !HidingOpening.isOpening(it) &&
            Hiding.isListed(it) &&
            HidingCloses.mayActFor(it) &&
            Hiding.shellAvailable()
    }

    /**
     * The watchdog's armed retry waits for an unlock that does not come while the phone is in hand; this watch is what
     * knows the transport is back.
     */
    private fun askForTheServerBack(hiding: Boolean) {
        if (hiding || Hiding.shellAvailable()) {
            hasAskedForServer = false
            return
        }
        if (hasAskedForServer) return
        if (!BackgroundPart.START.mayRunNow() || !ShizukuSettings.isWatchdogStartAllowed()) return
        hasAskedForServer = true

        Log.event(HidingEvent(SERVER_ASKED_BACK))
        runCatching {
                ShizukuReceiverStarter.start(applicationContext, forceStart = true, trigger = HIDING_WATCH)
            }
            .onFailure { note(SERVER_ASK_FAILED, it) }
    }

    private fun notify(notification: Notification) = notify(NOTIFICATION_ID, notification)

    private fun notify(id: Int, notification: Notification) {
        val _ = runCatching { notificationManager.notify(id, notification) }
    }

    private fun channel() {
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.hiding),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
        notificationManager.createChannelCompat(
            STATUS_CHANNEL_ID,
            getString(R.string.hiding_status_channel),
            NotificationManager.IMPORTANCE_NONE,
            showBadge = false,
        )
    }

    /** What the watch's own notification says. */
    private sealed interface WatchNotice {
        /** Shizuku went away, so nothing can be hidden; asks to start again. */
        data object Stopped : WatchNotice

        data object Paused : WatchNotice

        data object Hidden : WatchNotice

        data object Watching : WatchNotice
    }

    private fun notification(notice: WatchNotice): Notification {
        // Stopped and paused ask for an action; the rest only say the watch is doing its job.
        val channel =
            when (notice) {
                Stopped,
                Paused -> CHANNEL_ID
                Hidden,
                Watching -> STATUS_CHANNEL_ID
            }
        val builder =
            NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
                .setOngoing(true)

        when (notice) {
            Stopped ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_stopped_title))
                    .setContentText(getString(R.string.hiding_notification_stopped_text))
                    .setOngoing(false)
                    .addAction(0, getString(R.string.hiding_start_again), broadcast(Hiding.ACTION_RESUME_HIDING, 1))
            Paused ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_paused_title))
                    .setContentText(getString(R.string.hiding_notification_paused_text))
                    .addAction(0, getString(R.string.hiding_resume), broadcast(Hiding.ACTION_RESUME_HIDING, 1))
            Hidden ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_title))
                    .setContentText(getString(R.string.hiding_notification_text))
                    .addAction(0, getString(R.string.restore), broadcast(Hiding.ACTION_RESTORE_HIDING, 0))
            Watching -> idleContent(builder)
        }
        return builder.build()
    }

    private fun idleContent(builder: NotificationCompat.Builder) {
        val hiding = HidingLists.isActive()
        val rotating = RotationLock.applied()
        val rotationWaiting = rotationHasWork()
        val activeHolds = holds()
        val held = (activeHolds.firstOrNull { it.hasWork() } ?: activeHolds.firstOrNull())?.notice()
        val title =
            when {
                hiding -> R.string.hiding_notification_idle_title
                rotating != null -> R.string.rotation_notification_title
                rotationWaiting -> R.string.rotation_notification_watching_title
                held != null -> held.title
                else -> R.string.hiding_notification_idle_title
            }
        val text =
            when {
                hiding -> getString(R.string.hiding_notification_watching)
                rotating != null -> getString(R.string.rotation_notification_text, rotating.packageName)
                rotationWaiting -> getString(R.string.rotation_notification_watching)
                held != null -> getString(held.text)
                else -> getString(R.string.hiding_notification_watching)
            }
        builder.setContentTitle(getString(title)).setContentText(text)
    }

    private fun broadcast(action: String, requestCode: Int): PendingIntent =
        pendingBroadcast(requestCode, Intent(this, HidingRestoreReceiver::class.java).setAction(action))
}
