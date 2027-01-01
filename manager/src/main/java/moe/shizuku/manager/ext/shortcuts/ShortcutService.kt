package moe.shizuku.manager.ext.shortcuts

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.endIfAsked
import moe.shizuku.manager.utils.endService
import moe.shizuku.manager.utils.newShellProcess
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.retryForever
import moe.shizuku.manager.utils.startInFront
import moe.shizuku.manager.utils.tryStartForegroundSpecialUse

/**
 * Reads the buttons as the kernel reports them, beside the system rather than before it: every press keeps doing what
 * it does, and nothing is held back while a second button may still follow. Only the events that an extension named
 * leave this service, and only for that extension.
 */
class ShortcutService : Service() {
    companion object {
        private const val CHANNEL_ID = "ext_shortcuts"
        private val NOTIFICATION_ID = NotificationId.SHORTCUTS.value
        private val RETRY_PAUSE_MIN = 2.seconds

        internal fun refresh(context: Context) {
            val mayRun = context.isUserUnlockedCompat() && BackgroundPart.SHORTCUTS.mayRunNow()
            if (!mayRun || Shortcuts.active(context).isEmpty()) {
                context.endService(ShortcutService::class.java)
                return
            }
            runCatching { context.startInFront(ShortcutService::class.java) }.onFailure { context.noteFailure(it) }
        }

        internal fun Context.noteFailure(error: Throwable) =
            Shortcuts.active(this).keys.forEach {
                Log.event(ExtensionEvent(SHORTCUTS_FAILED, extension = it.value, detail = ErrorClass.of(error).value))
            }
    }

    private val wanted = MutableStateFlow(emptySet<ShortcutEvent>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val answering = Answering<ExtensionId>(scope)

    /** The delays of the phone's own actions outlive a restart, after which Shizuku may not run for long. */
    private val shutdownReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = scope.coroutineContext.job.cancel()
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager.createChannelCompat(
            CHANNEL_ID,
            getString(R.string.capability_shortcuts),
            NotificationManager.IMPORTANCE_MIN,
            showBadge = false,
        )
        val isInFront = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (!isInFront) return
        ContextCompat.registerReceiver(
            this,
            shutdownReceiver,
            IntentFilter(Intent.ACTION_SHUTDOWN),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        scope.launch {
            ShizukuStateMachine.asFlow()
                .combine(wanted) { state, events ->
                    if (state == ShizukuStateMachine.State.RUNNING) events else emptySet()
                }
                .distinctUntilChanged()
                .collectLatest { events ->
                    if (events.isNotEmpty()) {
                        coroutineScope {
                            launch { keepSystemActionsWaiting(this@ShortcutService, events) }
                            listen(events)
                        }
                    }
                }
        }
    }

    /** Every change to the extensions that listen comes through here, and the notification names them. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val _ = tryStartForegroundSpecialUse(NOTIFICATION_ID, notification()) { noteFailure(it) }
        if (endIfAsked(startId)) return START_NOT_STICKY
        wanted.value = Shortcuts.active(this).values.flatten().toSet()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.coroutineContext.job.cancel()
        // Not registered when the service could not come to the front.
        val _ = runCatching { unregisterReceiver(shutdownReceiver) }
        super.onDestroy()
    }

    private suspend fun listen(events: Set<ShortcutEvent>): Nothing =
        retryForever(RETRY_PAUSE_MIN) {
            val devices = buttonDevices(ShizukuShell.output("getevent -p 2>/dev/null").orEmpty(), events)
            if (devices.isNotEmpty()) newShellProcess(listenCommand(devices))?.let { read(it, events) }
        }

    private suspend fun read(process: Process, events: Set<ShortcutEvent>) {
        var held = HeldButtons()
        try {
            readLines(process) { line ->
                val step = ButtonEvent.parse(line)?.let(held::after) ?: return@readLines
                held = step.held
                step.pressed?.takeIf { it in events }?.let(::press)
            }
        } catch (e: IOException) {
            noteFailure(e)
        }
    }

    private fun press(event: ShortcutEvent) {
        val press = LuaValue.map("event" to LuaValue.of(event.wire))
        Shortcuts.active(this)
            .filterValues { event in it }
            .keys
            .forEach { id ->
                answering.offer(id) { ExtensionHost.tell(id, "on_shortcut", press, this) }
            }
    }

    private fun notification(): Notification {
        val lines =
            Shortcuts.active(this)
                .map { (id, events) ->
                    val name = ExtensionHost.find(id)?.manifest?.name ?: id.value
                    val combos = events.sorted().joinToString { getString(it.label) }
                    getString(R.string.shortcuts_notification_text, name, combos)
                }
                .sorted()
                .joinToString("\n")
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.shortcuts_notification_title))
            .setContentText(lines)
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines))
            .setContentIntent(pendingActivity(0, Intent(this, MainActivity::class.java)))
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}

/**
 * Until the output ends, or the caller is cancelled. The blocking read has a coroutine of its own: `collectLatest`
 * starts its block in place, so a read in it would keep the next value from ever arriving.
 */
@Throws(IOException::class)
internal suspend fun readLines(process: Process, onLine: (String) -> Unit) = coroutineScope {
    val reader = async(Dispatchers.IO) { runCatching { process.inputStream.bufferedReader().forEachLine(onLine) } }
    val read =
        try {
            reader.await()
        } finally {
            // A blocked read only ends when its stream does.
            val _ = runCatching { process.destroy() }
        }
    read.getOrThrow()
}

/** The listeners end when this app's end of the pipe closes, however it closes. */
internal fun listenCommand(devices: List<String>): String =
    devices.joinToString(
        prefix = "exec 3<&0; p=; ",
        separator = " ",
        postfix = " ( cat <&3; kill \$p ) >/dev/null & wait \$p",
    ) {
        "getevent -t $it & p=\"\$p \$!\";"
    }
