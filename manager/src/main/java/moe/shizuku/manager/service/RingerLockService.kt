package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.manage.RingerLock
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.createChannelCompat

/**
 * Holds the ringer mode while the keyguard is up.
 *
 * Event-driven via [AudioManager.RINGER_MODE_CHANGED_ACTION], screen state, and unlock broadcasts
 * so it burns zero CPU while idle instead of polling on a timer.
 */
class RingerLockService : Service() {

    companion object {
        private const val TAG = AppConstants.TAG
        private const val CHANNEL_ID = "ringer_lock"
        private const val NOTIFICATION_ID = 1453
        private const val RETRY_DELAY_MS = 1_000L

        /** Starts the watch when the feature is on, or stops it and clears the held mode. */
        fun refresh(context: Context) {
            val intent = Intent(context, RingerLockService::class.java)
            if (!RingerLock.hasWorkToDo()) {
                ShizukuSettings.setRingerLockMode(RingerLock.NO_MODE)
                runCatching { context.stopService(intent) }
                return
            }
            if (!context.isUserUnlockedCompat()) return

            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Diag.warn(TAG, "could not start the sound lock", it) }
        }

        /**
         * Starts the watch after a boot or an unlock, when it was armed before either.
         *
         * Not before the first unlock: the service is not direct-boot aware, and its watch has nothing to do until the
         * keyguard can be read.
         */
        fun startIfEnabled(context: Context, reason: String) {
            if (!RingerLock.hasWorkToDo() || !context.isUserUnlockedCompat()) return
            Diag.info(TAG, "starting the sound lock: $reason")
            refresh(context)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Unit>(Channel.CONFLATED)

    /** The mode the notification currently describes, so it is not posted on every pass. */
    private var shownMode = RingerLock.NO_MODE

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

        val notification = notification(RingerLock.NO_MODE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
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
        events.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        events.close()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch() {
        var held = ShizukuSettings.getRingerLockMode()
        var lastUnlocked = RingerLock.currentMode(this)

        while (events.receiveCatching().isSuccess) {
            if (!RingerLock.hasWorkToDo()) {
                ShizukuSettings.setRingerLockMode(RingerLock.NO_MODE)
                stopSelf()
                return
            }

            val locked = RingerLock.locked(this)
            val current = RingerLock.currentMode(this)

            if (!locked) {
                lastUnlocked = current
                if (held != RingerLock.NO_MODE) {
                    ShizukuSettings.setRingerLockMode(RingerLock.NO_MODE)
                    held = RingerLock.NO_MODE
                }
                notify(RingerLock.NO_MODE)
                continue
            }

            if (held == RingerLock.NO_MODE) {
                held = ShizukuSettings.getRingerLockMode().takeIf { it != RingerLock.NO_MODE } ?: lastUnlocked
                ShizukuSettings.setRingerLockMode(held)
            }

            if (current != RingerLock.NO_MODE && current != held) {
                Diag.info(
                    TAG,
                    "ringer mode changed to ${RingerLock.modeName(current)} while locked; " +
                        "putting it back to ${RingerLock.modeName(held)}",
                )
                if (!RingerLock.setMode(held)) {
                    Diag.warn(TAG, "could not put the ringer mode back; retrying once")
                    delay(RETRY_DELAY_MS)
                    if (RingerLock.locked(this) && RingerLock.currentMode(this) != held) {
                        RingerLock.setMode(held)
                    }
                }
            }

            notify(held)
        }
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java)
            .createChannelCompat(
                CHANNEL_ID,
                getString(R.string.sound_lock),
                NotificationManager.IMPORTANCE_LOW,
                showBadge = false,
            )
    }

    private fun notify(mode: Int) {
        if (mode == shownMode) return
        shownMode = mode
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(mode))
        }
    }

    private fun notification(mode: Int): Notification {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val text =
            if (mode == RingerLock.NO_MODE) {
                getString(R.string.ringer_lock_notification_watching)
            } else {
                getString(R.string.ringer_lock_notification_text, modeLabel(mode))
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

    private fun modeLabel(mode: Int): String =
        getString(
            when (mode) {
                AudioManager.RINGER_MODE_NORMAL -> R.string.ringer_lock_mode_normal
                AudioManager.RINGER_MODE_VIBRATE -> R.string.vibrate
                else -> R.string.ringer_lock_mode_silent
            }
        )
}
