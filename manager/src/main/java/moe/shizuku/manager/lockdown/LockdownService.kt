package moe.shizuku.manager.lockdown

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.foreground.Front
import moe.shizuku.manager.ext.foreground.front
import moe.shizuku.manager.ext.foreground.frontLooks
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.manage.AppLaunch
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.retryForever
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/** Closes what Android will not lock while a lockdown is on, and shows the way out of it. */
class LockdownService : Service() {
    companion object {
        private const val CHANNEL_ID = "lockdown"
        private val NOTIFICATION_ID = NotificationId.LOCKDOWN.value
        private val RETRY_PAUSE_MIN = 2.seconds
        private val REACTION_PAUSE = 300.milliseconds

        /** Of an app that cannot stay in front, such as one that stops as it opens. */
        private val REACTION_PAUSE_MAX = 1_200.milliseconds

        fun refresh(context: Context) {
            val mayRun = context.isUserUnlockedCompat() && BackgroundPart.LOCKDOWN.mayRunNow()
            if (!mayRun || !Lockdowns.isOn()) {
                context.endService(LockdownService::class.java)
                return
            }
            runCatching { context.startInFront(LockdownService::class.java) }.onFailure(::noteFailure)
        }

        internal fun noteFailure(error: Throwable) =
            Log.event(StateMachineEvent(BACKGROUND_TASK_FAILED, error = ErrorClass.of(error)))
    }

    private val scope: CoroutineScope = guardedScope()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.lockdown_channel),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
        if (!tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }) return
        scope.launch {
            ShizukuStateMachine.asFlow()
                .combine(Lockdowns.current) { state, lockdown ->
                    lockdown?.scope?.takeIf { state == ShizukuStateMachine.State.RUNNING }
                }
                .distinctUntilChanged()
                .collectLatest { guarded -> if (guarded != null) guard(guarded) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (endIfAsked(startId)) return START_NOT_STICKY
        if (!Lockdowns.isOn()) stopSelf(startId)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun guard(guarded: LockdownScope): Nothing {
        val others = PhoneLook.unsuspendable(this)
        retryForever(RETRY_PAUSE_MIN) {
            frontLooks(this)
                .catch { noteFailure(it) }
                .conflate()
                .collect { look ->
                    var front = look
                    // An app that opens takes a moment to give way, and may come back over what was put in front of it.
                    var pause = REACTION_PAUSE
                    while (react(guarded, front, others)) {
                        delay(pause)
                        pause = (pause * 2).coerceAtMost(REACTION_PAUSE_MAX)
                        front = front(this)
                    }
                }
        }
    }

    /** False when there is nothing to do. */
    private fun react(guarded: LockdownScope, front: Front, others: Unsuspendable): Boolean {
        val reaction = guarded.reactionTo(front.app, others)
        // The way out of the lockdown may lead through a screen of the settings, which is none into them.
        if (reaction != Reaction.LEAVE && HidingForeground.isOwnerAsked()) return false
        when (reaction) {
            Reaction.LEAVE -> Unit
            Reaction.GO_HOME -> Lockdowns.goHome()
            Reaction.BRING_BACK -> (guarded as? LockdownScope.Only)?.let { AppLaunch.open(it.app) }
        }
        return reaction != Reaction.LEAVE
    }

    private fun notification(): Notification {
        val unlock = pendingActivity(NOTIFICATION_ID, UnlockActivity.intent(this))
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.lockdown_title))
            .setContentText(getString(R.string.lockdown_notification_text))
            .setContentIntent(unlock)
            .addAction(0, getString(R.string.lockdown_leave), unlock)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
