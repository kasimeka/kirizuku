package moe.shizuku.manager.ext.settings

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.SettingsTable
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/** Tells extensions that a setting changed, as Android announces it. */
class SettingsWatchService : Service() {
    companion object {
        private const val CHANNEL_ID = "ext_settings"
        private val NOTIFICATION_ID = NotificationId.SETTINGS_WATCH.value

        internal fun refresh(context: Context) {
            val mayRun = context.isUserUnlockedCompat() && BackgroundPart.SETTINGS_WATCH.mayRunNow()
            if (!mayRun || SettingWatchers.active(context).isEmpty()) {
                context.endService(SettingsWatchService::class.java)
                return
            }
            runCatching { context.startInFront(SettingsWatchService::class.java) }.onFailure { context.noteFailure(it) }
        }

        internal fun Context.noteFailure(error: Throwable) =
            SettingWatchers.active(this).keys.forEach {
                Log.event(ExtensionEvent(SETTINGS_FAILED, extension = it.value, detail = ErrorClass.of(error).value))
            }
    }

    private val wanted = MutableStateFlow(emptyMap<ExtensionId, Set<AndroidSetting>>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.settings_watch_notification_title),
            NotificationManager.IMPORTANCE_MIN,
            showBadge = false,
        )
        if (!tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }) return
        scope.launch { watchEach(wanted, ::watch) }
    }

    /** Every change to the extensions that listen comes through here, and the notification names them. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (endIfAsked(startId)) return START_NOT_STICKY
        wanted.value = SettingWatchers.active(this)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Until it is cancelled. What changes while the hook runs is read once it returns, and only the latest of it. */
    private suspend fun watch(id: ExtensionId, settings: Set<AndroidSetting>) = coroutineScope {
        val looks = Channel<Unit>(Channel.CONFLATED)
        // Some settings can only be read through Shizuku.
        launch { ShizukuStateMachine.asFlow().collect { if (it == RUNNING) looks.send(Unit) } }
        launch {
            val observer =
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val _ = looks.trySend(Unit)
                    }
                }
            try {
                settings.forEach { contentResolver.registerContentObserver(it.uri(), false, observer) }
                looks.send(Unit)
                awaitCancellation()
            } finally {
                contentResolver.unregisterContentObserver(observer)
            }
        }
        tellNews(looks, { ExtensionSettings.news(id, settings) }) { run(id, it) }
    }

    /** The user can take the permission back, or it can run out, while the extension listens. */
    private suspend fun run(id: ExtensionId, change: SettingChange) {
        if (SettingWatchers.of(this, id)?.contains(change.setting) != true) {
            refresh(this)
            return
        }
        ExtensionHost.tell(id, "on_setting_changed", change.lua(), this)
    }

    private fun notification(): Notification {
        val names =
            SettingWatchers.active(this).keys.map { ExtensionHost.find(it)?.manifest?.name ?: it.value }.sorted()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.settings_watch_notification_title))
            .setContentText(names.joinToString())
            .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}

internal fun AndroidSetting.uri(): Uri =
    when (table) {
        SettingsTable.SYSTEM -> Settings.System.getUriFor(name)
        SettingsTable.SECURE -> Settings.Secure.getUriFor(name)
        SettingsTable.GLOBAL -> Settings.Global.getUriFor(name)
    }

internal fun SettingChange.lua() =
    record("name" to setting.toString().lua(), "value" to value?.lua(), "previous" to previous?.lua())
