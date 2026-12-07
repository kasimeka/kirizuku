package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.manage.ForceDark
import moe.shizuku.manager.manage.ForceDarkHold
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingActivityWatcher
import moe.shizuku.manager.manage.HidingCloses
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.HidingWatchCore
import moe.shizuku.manager.manage.RotationLock
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.receiver.HidingRestoreReceiver
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast
import moe.shizuku.manager.utils.startForegroundSpecialUse

/**
 * Holds the hiding lists, force dark and forced rotation for exactly as long as their app is in front. A foreground
 * service, because a process killed between polls would leave the device hidden. Polls: the shell has no foreground-app
 * API to listen to, and one filtered dumpsys is ~20 ms.
 */
class HidingWatchService : Service() {

    companion object {
        private const val TAG = AppConstants.TAG

        private const val CHANNEL_ID = "hiding"
        private const val NOTIFICATION_ID = 1452

        private const val POLL_MS = 1200L

        private const val IDLE_MS = 1500L
        private const val START_RETRY_MS = 20_000L

        /** Starts or stops (restoring everything) the watch after a list changes. Runs shell commands: not on main. */
        fun refresh(context: Context) {
            val intent = Intent(context, HidingWatchService::class.java)
            if (!isArmed()) {
                Hiding.restoreAll()
                ForceDarkHold.restore()
                RotationLock.restore()
                runCatching { context.stopService(intent) }
                return
            }

            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Diag.warn(TAG, "could not start the hiding watch", it) }
            wake()
        }

        fun isArmed(): Boolean = HidingLists.hasWorkToDo() || ForceDark.hasWorkToDo() || RotationOverride.hasForceWork()

        /** Not direct-boot aware, so before the first unlock the platform does not find it; the unlock calls again. */
        fun startIfArmed(context: Context, reason: String) {
            if (!context.isUserUnlockedCompat() || !isArmed()) return
            val app = context.applicationContext
            thread(name = "hiding-watch-start") {
                Diag.info(TAG, "starting the hiding watch: $reason")
                refresh(app)
            }
        }

        fun isRunning(): Boolean = running.get()

        /**
         * A start now would write the held debugging toggle back on. Includes a hide-then-open's hold, which hides from
         * the launch activity before any pass of this watch has set [holding].
         */
        fun holding(): Boolean = (holding.get() ?: HidingOpening.pendingOpening()) != null

        private val holding = AtomicReference<String?>(null)

        private val running = AtomicBoolean(false)

        private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

        fun wake() {
            wakeSignal.trySend(Unit)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var lastStartAttempt = 0L

    /** Hiding a transport cuts adb, so logcat is the only record of the hidden window: one line per change. */
    private var lastLoggedState: String? = null

    /**
     * Restarted once per launch, not on a cooldown: the relaunch comes straight back to the front. Cleared when another
     * app is in front, not when nothing is hidden (a failed hide would then restart it every pass).
     */
    private var restartedFor: String? = null

    private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running.set(true)
        channel()

        scope.launch { HidingGrants.ensureQuietly() }

        val notification =
            notification(
                hidingFor = null,
                paused = HidingLists.isPaused(),
                forcingDark = ForceDarkHold.isApplied(),
            )
        startForegroundSpecialUse(NOTIFICATION_ID, notification)

        scope.launch { watch() }
    }

    /** Sticky: the watch is the only thing that knows the settings are hidden. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running.set(false)
        holding.set(null)
        runCatching { HidingActivityWatcher.detach() }
        // Device-wide; without a shell restore keeps its saved base for the next watch.
        runCatching { RotationLock.restore() }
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
            when (val next = pass()) {
                Next.Stop -> return
                is Next.Sleep -> delay(next.ms)
                is Next.Wait ->
                    when (val delay = next.delay) {
                        HidingWatchCore.WatchDelay.WaitForEvent -> wakeSignal.receive()
                        is HidingWatchCore.WatchDelay.PollAfter ->
                            withTimeoutOrNull(delay.delayMs) { wakeSignal.receive() }
                    }
            }
        }
    }

    private fun pass(): Next {
        if (!isArmed()) return disarm()
        val restoreTrigger =
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = false,
                accessibilityHidden = Hiding.isHeld(Signal.ACCESSIBILITY),
                hasUsageAccess = HidingForeground.hasUsageAccess(),
                hasShell = Hiding.shellAvailable(),
            ) ?: return stopUnavailable()

        val listedNow = if (HidingLists.isPaused()) emptySet() else Hiding.activeListedPackages()
        HidingActivityWatcher.sync(listedNow) { wake() }

        // Rotation and force dark apply whether or not hiding is paused.
        val foreground =
            runCatching { HidingForeground.foregroundPackage() }
                .onFailure { Diag.warn(TAG, "the foreground read failed", it) }
                .getOrNull()
        holdRotationAndDark(foreground)

        return if (HidingLists.isPaused()) pausedPass() else activePass(foreground, restoreTrigger)
    }

    private fun disarm(): Next {
        holding.set(null)
        HidingActivityWatcher.detach()
        Hiding.restoreAll()
        ForceDarkHold.restore()
        RotationLock.restore()
        notify(notification(hidingFor = null, paused = false))
        stopSelf()
        return Next.Stop
    }

    private fun stopUnavailable(): Next {
        HidingActivityWatcher.detach()
        Hiding.restoreAll()
        RotationLock.restore()
        notify(notification(hidingFor = null, paused = false, unavailable = true))
        stopSelf()
        return Next.Stop
    }

    private fun holdRotationAndDark(foreground: String?) {
        runCatching {
                if (RotationOverride.hasForceWork()) RotationLock.applyFor(foreground) else RotationLock.restore()
            }
            .onFailure { Diag.warn(TAG, "the rotation pass failed", it) }

        runCatching { if (ForceDark.hasWorkToDo()) ForceDarkHold.applyFor(foreground) else ForceDarkHold.restore() }
            .onFailure { Diag.warn(TAG, "the force dark pass failed", it) }
    }

    private fun pausedPass(): Next {
        if (!paused) {
            holding.set(null)
            Hiding.restoreAll()
            notify(notification(hidingFor = null, paused = true))
            paused = true
        }
        return Next.Wait(HidingWatchCore.WatchDelay.PollAfter(IDLE_MS))
    }

    private fun activePass(foreground: String?, restoreTrigger: HidingWatchCore.RestoreTrigger): Next {
        paused = false

        val restartTarget = restartTarget(foreground)
        if (restartTarget != null) {
            // Before the attempt: a failed force-stop would otherwise be retried every pass.
            restartedFor = restartTarget
            if (runCatching { HidingOpening.restartForLaunch(restartTarget) }.getOrDefault(false)) {
                Diag.info(TAG, "restarted $restartTarget so it reads the hidden settings")
            }
            return Next.Sleep(POLL_MS)
        }

        val hidingFor =
            runCatching { Hiding.reconcile() }.onFailure { Diag.warn(TAG, "the hiding pass failed", it) }.getOrNull()
        holding.set(hidingFor)

        restartedFor = HidingOpening.restartMarkerAfter(restartedFor, foreground, packageName)
        // A close ends the session even while the app is still named in front.
        HidingCloses.takeUserClose()?.let { closed ->
            if (restartedFor == closed.first) restartedFor = null
        }

        notify(notification(hidingFor, paused = false, forcingDark = ForceDarkHold.isApplied()))
        logState(hidingFor)
        askForTheServerBack(hidingFor)

        return Next.Wait(
            HidingWatchCore.nextWatchDelay(
                holding = hidingFor != null || HidingOpening.pendingOpening() != null,
                hasFastHideHook = HidingActivityWatcher.isAttached(),
                hasAuxWork = ForceDark.hasWorkToDo() || RotationOverride.hasForceWork(),
                trigger = restoreTrigger,
            )
        )
    }

    /**
     * A listed app that came to the front has already read the settings; only a new process reads the hidden ones.
     * Asked before the pass hides anything: hiding Shizuku's transport kills the shell the restart needs.
     */
    private fun restartTarget(foreground: String?): String? = foreground?.takeIf {
        it != restartedFor &&
            it != holding.get() &&
            HidingOpening.isRestartOnOpenEnabled() &&
            !HidingOpening.isOpening(it) &&
            Hiding.isListed(it) &&
            HidingCloses.mayActFor(it) &&
            Hiding.shellAvailable()
    }

    private fun logState(hidingFor: String?) {
        val state =
            Signal.entries.joinToString(" ") { signal ->
                when {
                    !HidingLists.isSignalEnabled(signal) -> "${signal.name}=off"
                    HidingLists.appsFor(signal).isEmpty() -> "${signal.name}=off-list"
                    Hiding.isHidden(signal) -> "${signal.name}=HIDDEN"
                    else -> "${signal.name}=visible"
                }
            }
        if (state == lastLoggedState) return
        lastLoggedState = state
        Diag.info(TAG, "hiding for ${hidingFor ?: "nothing"} | $state")
    }

    /**
     * The watchdog's armed retry waits for an unlock that does not come while the phone is in hand; this watch is what
     * knows the transport is back.
     */
    private fun askForTheServerBack(hidingFor: String?) {
        if (hidingFor != null) return
        if (Hiding.shellAvailable()) return
        // The starter clears this flag, so asking would turn the user's stop into a start.
        if (ShizukuSettings.getManuallyStopped()) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastStartAttempt < START_RETRY_MS) return
        lastStartAttempt = now

        Diag.info(TAG, "nothing is hidden and the server is down: asking for a start")
        runCatching { ShizukuReceiverStarter.start(applicationContext, forceStart = true, reason = "hiding-watch") }
            .onFailure { Diag.warn(TAG, "asking for a start failed", it) }
    }

    private fun notify(notification: Notification) {
        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
    }

    private fun channel() {
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.hiding),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
    }

    private fun notification(
        hidingFor: String?,
        paused: Boolean,
        unavailable: Boolean = false,
        forcingDark: Boolean = false,
    ): Notification {
        val builder =
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
                .setOngoing(true)

        when {
            unavailable ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_stopped_title))
                    .setContentText(getString(R.string.hiding_notification_stopped_text))
                    .setOngoing(false)
                    .addAction(0, getString(R.string.hiding_start_again), broadcast(Hiding.ACTION_RESUME_HIDING, 1))
            paused ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_paused_title))
                    .setContentText(getString(R.string.hiding_notification_paused_text))
                    .addAction(0, getString(R.string.hiding_resume), broadcast(Hiding.ACTION_RESUME_HIDING, 1))
            hidingFor == null -> idleContent(builder, forcingDark)
            else ->
                builder
                    .setContentTitle(getString(R.string.hiding_notification_title))
                    .setContentText(getString(R.string.hiding_notification_text))
                    .addAction(0, getString(R.string.restore), broadcast(Hiding.ACTION_RESTORE_HIDING, 0))
        }
        return builder.build()
    }

    private fun idleContent(builder: NotificationCompat.Builder, forcingDark: Boolean) {
        val hiding = HidingLists.isActive()
        val rotating = RotationLock.applied()
        val rotationWaiting = RotationOverride.hasForceWork()
        val title =
            when {
                hiding -> R.string.hiding_notification_idle_title
                rotating != null -> R.string.rotation_notification_title
                rotationWaiting -> R.string.rotation_notification_watching_title
                else -> R.string.force_dark_notification_title
            }
        val text =
            when {
                hiding -> getString(R.string.hiding_notification_watching)
                rotating != null -> getString(R.string.rotation_notification_text, rotating.packageName)
                rotationWaiting -> getString(R.string.rotation_notification_watching)
                forcingDark -> getString(R.string.force_dark_notification_text)
                else -> getString(R.string.force_dark_notification_watching)
            }
        builder.setContentTitle(getString(title)).setContentText(text)
    }

    private fun broadcast(action: String, requestCode: Int): PendingIntent =
        pendingBroadcast(requestCode, Intent(this, HidingRestoreReceiver::class.java).setAction(action))
}
