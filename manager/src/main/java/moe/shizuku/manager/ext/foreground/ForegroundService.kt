package moe.shizuku.manager.ext.foreground

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.users.labelOf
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

/** Tells extensions which app came to the front. Only what an extension asked for starts any of its code. */
class ForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "ext_foreground"
        private val NOTIFICATION_ID = NotificationId.APP_WATCH.value
        private const val GRACE_CHANNEL_ID = "ext_foreground_grace"
        private val GRACE_NOTIFICATION_ID = NotificationId.APP_WATCH_GRACE.value
        private val RETRY_PAUSE_MIN = 10.seconds
        private const val ACTION_SKIP_GRACE = "moe.shizuku.manager.action.SKIP_EXTENSION_GRACE"
        private const val ACTION_ADD_MINUTE = "moe.shizuku.manager.action.ADD_EXTENSION_GRACE_MINUTE"
        private const val SCHEME = "extension"

        internal fun refresh(context: Context) {
            val mayRun = context.isUserUnlockedCompat() && BackgroundPart.APP_WATCH.mayRunNow()
            if (!mayRun || ForegroundListeners.active(context).isEmpty()) {
                context.endService(ForegroundService::class.java)
                return
            }
            runCatching { context.startInFront(ForegroundService::class.java) }.onFailure { context.noteFailure(it) }
        }

        internal fun Context.noteFailure(error: Throwable) =
            ForegroundListeners.active(this).keys.forEach {
                Log.event(ExtensionEvent(FOREGROUND_FAILED, extension = it.value, detail = ErrorClass.of(error).value))
            }
    }

    /** The telling of one extension, and what its notification's buttons were pressed for. */
    private class Teller(val listening: Listening, val asks: MutableStateFlow<GraceAsks>, val job: Job)

    private val wanted = MutableStateFlow(emptyMap<ExtensionId, Listening>())
    private val front = MutableStateFlow<Front?>(null)
    private val tellers = ConcurrentHashMap<ExtensionId, Teller>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.foreground_notification_title),
            NotificationManager.IMPORTANCE_MIN,
            showBadge = false,
        )
        notificationManager.createChannelCompat(
            GRACE_CHANNEL_ID,
            getString(R.string.foreground_grace_channel),
            NotificationManager.IMPORTANCE_LOW,
            showBadge = false,
        )
        if (!tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }) return

        scope.launch {
            ShizukuStateMachine.asFlow()
                .combine(wanted) { state, listeners ->
                    state == ShizukuStateMachine.State.RUNNING && listeners.isNotEmpty()
                }
                .distinctUntilChanged()
                .collectLatest { isWatching -> if (isWatching) watch() }
        }
        scope.launch { wanted.collect { settle(it) } }
    }

    /** An extension whose wishes are the same keeps its teller, and with it the graces that are running. */
    private suspend fun settle(listeners: Map<ExtensionId, Listening>) {
        tellers
            .filter { (id, teller) -> listeners[id] != teller.listening }
            .forEach { (id, teller) ->
                teller.job.cancelAndJoin()
                tellers.remove(id)
            }
        (listeners - tellers.keys).forEach { (id, listening) ->
            val asks = MutableStateFlow(GraceAsks())
            tellers[id] = Teller(listening, asks, scope.launch { tell(id, listening, asks) })
        }
    }

    private suspend fun tell(id: ExtensionId, listening: Listening, asks: Flow<GraceAsks>) {
        var shown = emptyMap<FrontApp, Long>()
        try {
            tell(front.filterNotNull().combine(asks, ::Seen), listening) { step ->
                if (step.known.graces != shown) {
                    shown = step.known.graces
                    showGraces(id, shown)
                }
                step.changes.forEach { run(id, it) }
            }
        } finally {
            showGraces(id, emptyMap())
        }
    }

    /** Every change to the extensions that listen comes through here, and the notification names them. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (endIfAsked(startId)) return START_NOT_STICKY
        intent?.asksForGrace()
        wanted.value = ForegroundListeners.active(this)
        return START_STICKY
    }

    private fun Intent.asksForGrace() {
        val asks = data?.schemeSpecificPart?.let(ExtensionId::parse)?.let { tellers[it] }?.asks ?: return
        when (action) {
            ACTION_SKIP_GRACE -> asks.update { it.copy(skips = it.skips + 1) }
            ACTION_ADD_MINUTE -> asks.update { it.copy(minutes = it.minutes + 1) }
        }
    }

    override fun onDestroy() {
        scope.coroutineContext.job.cancel()
        super.onDestroy()
    }

    private suspend fun watch(): Nothing =
        retryForever(RETRY_PAUSE_MIN) {
            frontChanges(this).catch { noteFailure(it) }.collect { front.value = it }
        }

    /** The user can take the permission back, or it can run out, while the extension is listened for. */
    private suspend fun run(id: ExtensionId, change: AppChange) {
        if (ForegroundListeners.of(this, id) == null) {
            refresh(this)
            return
        }
        ExtensionHost.tell(id, "on_app_changed", change.lua(), this)
    }

    private fun notification(): Notification {
        val names =
            ForegroundListeners.active(this).keys.map { ExtensionHost.find(it)?.manifest?.name ?: it.value }.sorted()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.foreground_notification_title))
            .setContentText(names.joinToString())
            .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun showGraces(id: ExtensionId, graces: Map<FrontApp, Long>) {
        val lastEndsAtMs = graces.values.maxOrNull()
        if (lastEndsAtMs == null) {
            val _ = runCatching { notificationManager.cancel(id.value, GRACE_NOTIFICATION_ID) }
            return
        }
        val remainingMs = (lastEndsAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(1)
        val endsAtMs = System.currentTimeMillis() + remainingMs
        val names = graces.entries.sortedBy { it.value }.joinToString { labelOf(it.key.app) }
        val time = DateFormat.getTimeFormat(this).format(Date(endsAtMs))
        val notification =
            NotificationCompat.Builder(this, GRACE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(ExtensionHost.find(id)?.manifest?.name ?: id.value)
                .setContentText(getString(R.string.foreground_grace_text, names, time))
                .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
                .setWhen(endsAtMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(remainingMs)
                .setOnlyAlertOnce(true)
                .addAction(0, getString(R.string.foreground_grace_end_now), graceAction(id, ACTION_SKIP_GRACE))
                .addAction(0, getString(R.string.hiding_add_minute), graceAction(id, ACTION_ADD_MINUTE))
                .build()
        val _ = runCatching { notificationManager.notify(id.value, GRACE_NOTIFICATION_ID, notification) }
    }

    private fun graceAction(id: ExtensionId, action: String): PendingIntent =
        PendingIntent.getForegroundService(
            this,
            0,
            Intent(action, Uri.fromParts(SCHEME, id.value, null), this, ForegroundService::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/**
 * Until the caller is cancelled. What changes while [onStep] runs is read once it returns, and only the latest of it.
 * The wait for a grace to end stops with the processor, so with the screen off it may end late.
 */
internal suspend fun tell(
    seen: Flow<Seen>,
    listening: Listening,
    nowMs: () -> Long = SystemClock::elapsedRealtime,
    onStep: suspend (KnownStep) -> Unit,
) {
    var known = Known.NOTHING
    var current = seen.first()
    while (true) {
        val step = known.after(current, nowMs(), listening)
        known = step.known
        onStep(step)
        val last = current
        val next = suspend { seen.first { it != last } }
        val wakeAtMs = step.wakeAtMs
        current =
            if (wakeAtMs == null) next()
            else withTimeoutOrNull((wakeAtMs - nowMs()).coerceAtLeast(0)) { next() } ?: last
    }
}

internal fun AppChange.lua(): LuaValue =
    record("event" to moment.wire.lua(), "app" to app?.lua(), "previous" to previous?.lua())

internal fun FrontApp.lua(): LuaValue = app.lua("is_home" to isHome.lua())
