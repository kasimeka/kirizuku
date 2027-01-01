package moe.shizuku.manager.toolbox.ringerlock

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RingerLockEvent
import moe.shizuku.manager.log.WatchCause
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
 * Holds the ringer mode while the keyguard is up.
 *
 * Event-driven via [AudioManager.RINGER_MODE_CHANGED_ACTION], screen state, and unlock broadcasts so it burns zero CPU
 * while idle instead of polling on a timer.
 */
class RingerLockService : Service() {

    companion object {
        private const val CHANNEL_ID = "ringer_lock"
        private val NOTIFICATION_ID = NotificationId.RINGER_LOCK.value
        private const val RETRY_DELAY_MS = 1_000L

        /** Starts the watch when the feature is on, or stops it and clears the held mode. */
        fun refresh(context: Context) {
            val isOn = ExtensionHost.isExtensionEnabled(context, "ringerlock") && RingerLock.hasWorkToDo()
            if (!isOn || !BackgroundPart.SOUND_LOCK.mayRunNow()) {
                ShizukuSettings.setRingerLockMode(null)
                context.endService(RingerLockService::class.java)
                return
            }
            if (!context.isUserUnlockedCompat()) return

            runCatching { context.startInFront(RingerLockService::class.java) }
                .onFailure { Log.event(RingerLockEvent(START_FAILED, error = ErrorClass.of(it))) }
        }

        /**
         * Starts the watch after a boot or an unlock, when it was armed before either.
         *
         * Not before the first unlock: the service is not direct-boot aware, and its watch has nothing to do until the
         * keyguard can be read.
         */
        fun startIfEnabled(context: Context, cause: WatchCause) {
            if (
                !ExtensionHost.isExtensionEnabled(context, "ringerlock") ||
                    !RingerLock.hasWorkToDo() ||
                    !context.isUserUnlockedCompat()
            ) {
                return
            }
            Log.event(RingerLockEvent(STARTING, cause = cause))
            refresh(context)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Unit>(Channel.CONFLATED)

    /** The mode the notification currently describes, so it is not posted on every pass. */
    private var shownMode: RingerMode? = null

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                events.trySend(Unit)
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel()

        val notification = notification(null)
        if (
            !tryStartForegroundSpecialUse(NOTIFICATION_ID, notification) {
                Log.event(RingerLockEvent(START_FAILED, error = ErrorClass.of(it)))
            }
        ) {
            return
        }

        registerNotExportedReceiver(
            receiver,
            IntentFilter().apply {
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )

        events.trySend(Unit)
        scope.launch { watch() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (endIfAsked(startId)) return START_NOT_STICKY
        events.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        val _ = runCatching { unregisterReceiver(receiver) }
        events.close()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch() {
        var held = ShizukuSettings.getRingerLockMode()
        var lastUnlocked = RingerLock.currentMode(this)

        while (events.receiveCatching().isSuccess) {
            if (!RingerLock.hasWorkToDo()) {
                ShizukuSettings.setRingerLockMode(null)
                stopSelf()
                return
            }

            val locked = RingerLock.locked(this)
            val current = RingerLock.currentMode(this)

            if (!locked) {
                lastUnlocked = current
                if (held != null) {
                    ShizukuSettings.setRingerLockMode(null)
                    held = null
                }
                notify(null)
                continue
            }

            if (held == null) {
                held = ShizukuSettings.getRingerLockMode() ?: lastUnlocked
                ShizukuSettings.setRingerLockMode(held)
            }

            val mode = held
            if (mode != null && current != null && current != mode) putBack(mode, current)

            notify(held)
        }
    }

    private suspend fun putBack(held: RingerMode, current: RingerMode) {
        Log.event(RingerLockEvent(PUTTING_BACK, held = held.platform, current = current.platform))
        if (RingerLock.setMode(held)) return
        Log.event(RingerLockEvent(PUT_BACK_FAILED, held = held.platform, current = current.platform))
        delay(RETRY_DELAY_MS)
        if (RingerLock.locked(this) && RingerLock.currentMode(this) != held) RingerLock.setMode(held)
    }

    private fun channel() {
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.sound_lock),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
    }

    private fun notify(mode: RingerMode?) {
        if (mode == shownMode) return
        shownMode = mode
        val _ = runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(mode))
        }
    }

    private fun notification(mode: RingerMode?): Notification {
        val open = pendingActivity(0, Intent(this, MainActivity::class.java))

        val text =
            if (mode == null) {
                getString(R.string.ringer_lock_notification_watching)
            } else {
                getString(R.string.ringer_lock_notification_text, getString(mode.labelRes))
            }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.ringer_lock_notification_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
