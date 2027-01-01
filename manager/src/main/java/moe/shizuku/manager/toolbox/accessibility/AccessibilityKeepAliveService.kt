package moe.shizuku.manager.toolbox.accessibility

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.log.AccessibilityListEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/**
 * Keeps pinned accessibility services switched on.
 *
 * Android, and battery savers in particular, can drop a service out of the enabled list without asking. A service that
 * was locked is put back the next time this looks, which is why the notification is ongoing: while it is up, the user
 * can see that something is being held on.
 *
 * Three triggers rather than a poll alone. The content observer catches a change as it happens, the screen-on broadcast
 * catches the moment a service is most likely to have been killed in the background, and the minute heartbeat catches
 * changes that produce neither. The check itself is one preference read and one secure-settings read, and writes only
 * when something is missing.
 */
class AccessibilityKeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "accessibility"
        private val NOTIFICATION_ID = NotificationId.ACCESSIBILITY.value

        /** How long after the screen comes on, or the list changes, the look is taken: long enough to settle. */
        private const val SCREEN_ON_DELAY_MS = 1_500L
        private const val LIST_CHANGE_DELAY_MS = 500L

        /** Starts the daemon when there is something to keep on, and stops it when there is not. */
        fun refresh(context: Context) {
            if (!BackgroundPart.ACCESSIBILITY_LOCK.mayRunNow() || AccessibilityKeepAlive.wanted(context).isEmpty()) {
                context.endService(AccessibilityKeepAliveService::class.java)
                return
            }
            runCatching { context.startInFront(AccessibilityKeepAliveService::class.java) }
                .onFailure {
                    Log.event(AccessibilityListEvent(KEEP_ALIVE_START_FAILED, ErrorClass.of(it)))
                }
        }

        fun stop(context: Context) {
            context.endService(AccessibilityKeepAliveService::class.java)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observer: ContentObserver? = null
    private val looks = Channel<Unit>(Channel.CONFLATED)

    private val screenOn =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_USER_PRESENT) {
                    schedule(SCREEN_ON_DELAY_MS)
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        channel()
        startAsForeground()
        scope.launch { lookWhenAsked() }

        observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    schedule(LIST_CHANGE_DELAY_MS)
                }
            }
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            observer!!,
        )

        registerNotExportedReceiver(
            screenOn,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )

        schedule(0L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (endIfAsked(startId)) return START_NOT_STICKY
        schedule(0L)
        return START_STICKY
    }

    override fun onDestroy() {
        observer?.let { contentResolver.unregisterContentObserver(it) }
        observer = null
        val _ = runCatching { unregisterReceiver(screenOn) }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    internal fun schedule(delayMs: Long) {
        scope.launch {
            if (delayMs > 0) delay(delayMs)
            looks.send(Unit)
        }
    }

    /** What is asked for meanwhile becomes one look, a gap after the last. */
    private suspend fun lookWhenAsked() {
        var pace = RestorePace.CALM
        looks.consumeEach {
            if (check()) pace = pace.afterRestore(SystemClock.elapsedRealtime())
            delay(pace.gapMs(SystemClock.elapsedRealtime()))
        }
    }

    /** Whether something had to be put back. */
    private fun check(): Boolean {
        if (AccessibilityKeepAlive.wanted(this).isEmpty()) {
            stopSelf()
            return false
        }

        val restored =
            runCatching { AccessibilitySettings.restoreMissing(this) }
                .onFailure { Log.event(AccessibilityListEvent(CHECK_FAILED, ErrorClass.of(it))) }
                .getOrDefault(false)
        if (restored) Log.event(AccessibilityListEvent(PINNED_RESTORED))
        return restored
    }

    private fun channel() {
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.accessibility_services),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
    }

    private fun startAsForeground() {
        val open = pendingActivity(0, Intent(this, MainActivity::class.java))
        val notification =
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(getString(R.string.accessibility_notification_title))
                .setContentText(getString(R.string.accessibility_notification_text))
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()

        val _ =
            tryStartForegroundSpecialUse(NOTIFICATION_ID, notification) {
                Log.event(AccessibilityListEvent(CHECK_FAILED, ErrorClass.of(it)))
            }
    }
}
