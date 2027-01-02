package moe.shizuku.manager.trial

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.app.ExtensionOpenActivity
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.users.labelOf
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/** Watches what the app of a [Trial] tries, and shows the way to end it. */
class TrialService : Service() {
    companion object {
        private const val CHANNEL_ID = "trial"
        private const val ACTION_END = "moe.shizuku.manager.action.END_TRIAL"
        private val NOTIFICATION_ID = NotificationId.TRIAL.value
        private val LOOK_PAUSE = 1_500.milliseconds

        fun refresh(context: Context) {
            val mayRun = context.isUserUnlockedCompat() && BackgroundPart.TRIAL.mayRunNow()
            if (!mayRun || !Trials.isOn()) {
                context.endService(TrialService::class.java)
                return
            }
            runCatching { context.startInFront(TrialService::class.java) }.onFailure(::noteFailure)
        }

        internal fun noteFailure(error: Throwable) =
            Log.event(StateMachineEvent(BACKGROUND_TASK_FAILED, error = ErrorClass.of(error)))
    }

    private val scope: CoroutineScope = guardedScope()

    /** Whether something could not be put back when the user ended it. */
    @Volatile private var hasFailed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.trial_channel),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
        if (!tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }) return
        scope.launch { ShizukuStateMachine.asFlow().collectLatest { if (it == RUNNING) watch() } }
        scope.launch {
            Trials.current.collect {
                if (it?.isOver == false) notificationManager.notify(NOTIFICATION_ID, notification())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (endIfAsked(startId)) return START_NOT_STICKY
        if (intent?.action == ACTION_END) {
            scope.launch {
                Trials.look()
                hasFailed = !Trials.end(applicationContext)
                if (hasFailed) notificationManager.notify(NOTIFICATION_ID, notification())
            }
        }
        if (!Trials.isOn()) stopSelf(startId)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch(): Nothing {
        while (true) {
            Trials.look()
            if (hasFailed) hasFailed = !Trials.end(applicationContext)
            delay(LOOK_PAUSE)
        }
    }

    private fun text(tries: Int): String =
        when {
            hasFailed -> getString(R.string.trial_end_failed)
            tries == 0 -> getString(R.string.trial_tries_none)
            else -> resources.getQuantityString(R.plurals.trial_tries, tries, tries)
        }

    private fun notification(): Notification {
        val trial = Trials.current.value
        val tries = trial?.tries?.values?.sumOf { it.count } ?: 0
        val end =
            PendingIntent.getForegroundService(
                this,
                0,
                Intent(ACTION_END, null, this, TrialService::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.trial_title, trial?.let { labelOf(it.app) }.orEmpty()))
            .setContentText(text(tries))
            .setContentIntent(
                trial?.let { pendingActivity(NOTIFICATION_ID, ExtensionOpenActivity.opening(this, it.owner)) }
            )
            .addAction(0, getString(R.string.trial_end), end)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
