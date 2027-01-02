package moe.shizuku.manager.accesslog

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.foreground.Front
import moe.shizuku.manager.ext.foreground.frontChanges
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.retryForever
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/** Keeps the [AccessLog] up to date while an extension wants it, and is gone otherwise. */
class AccessLogService : Service() {
    companion object {
        private const val CHANNEL_ID = "access_log"
        private val NOTIFICATION_ID = NotificationId.ACCESS_LOG.value
        private val RETRY_PAUSE_MIN = 10.seconds

        /** What happens in the background is read so often. This waits with the processor, and never wakes it. */
        private val LOOK_PAUSE = 15.minutes

        internal fun refresh(context: Context) {
            val isKept = context.isUserUnlockedCompat() && AccessLoggers.active(context).isNotEmpty()
            if (context.isUserUnlockedCompat() && !isKept && STORED_ACCESS_LOG.file(context).exists()) {
                AccessLoggers.noteGap(context)
                AccessLog.pruneLater(context)
            }
            if (!isKept || !BackgroundPart.ACCESS_LOG.mayRunNow()) {
                context.endService(AccessLogService::class.java)
                return
            }
            runCatching { context.startInFront(AccessLogService::class.java) }.onFailure { context.noteFailure(it) }
        }

        internal fun Context.noteFailure(error: Throwable) =
            AccessLoggers.active(this).keys.forEach {
                Log.event(ExtensionEvent(ACCESS_LOG_FAILED, extension = it.value, detail = ErrorClass.of(error).value))
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.access_log_title),
            NotificationManager.IMPORTANCE_MIN,
            showBadge = false,
        )
        if (!tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }) return
        scope.launch { ShizukuStateMachine.asFlow().collectLatest { if (it == RUNNING) watch() } }
    }

    /** Every change to the extensions that keep the log comes through here, and the notification names them. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        return if (endIfAsked(startId)) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch(): Nothing =
        retryForever(RETRY_PAUSE_MIN) {
            val nowMs = System.currentTimeMillis()
            if (AccessLoggers.endGap(this)) AccessLog.store(this).skipTo(nowMs)
            val session = AccessLog.startWatching(nowMs)
            try {
                merge<Front?>(frontChanges(this).map { it }, looks())
                    .catch { noteFailure(it) }
                    .collect { front ->
                        val news =
                            if (front == null) AccessLog.read(this)
                            else AccessLog.turnTo(this, session, front.app?.takeUnless { it.isHome }?.app)
                        AccessLog.tellLater(this, news)
                    }
            } finally {
                AccessLog.stopWatching(session)
            }
        }

    private fun looks(): Flow<Front?> = flow {
        while (true) {
            delay(LOOK_PAUSE)
            emit(null)
        }
    }

    private fun notification(): Notification {
        val names = AccessLoggers.active(this).keys.map { ExtensionHost.find(it)?.manifest?.name ?: it.value }.sorted()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.access_log_title))
            .setContentText(names.joinToString())
            .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}
