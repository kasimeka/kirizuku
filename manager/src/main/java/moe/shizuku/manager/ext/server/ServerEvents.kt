package moe.shizuku.manager.ext.server

import android.content.Context
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ServerEvent
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.InstalledExtension
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.manage.LabsReapply
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ServerMoment
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/** What each extension was told last, by its id. */
internal val STORED_SERVER_EVENTS =
    StoredPreferences("ext_server_events", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.MOMENTARY)))

/**
 * Runs the `on_server_changed` hook of the extensions that list an event. Each hears its events in order and by itself,
 * so that a slow one holds up no other.
 */
internal object ServerEvents {
    /** A server answers a process that has just begun only after a moment. */
    private const val BINDER_GRACE_MS = 3_000L

    /** Of an extension that takes longer over each than they come, the oldest are dropped. */
    private const val WAITING_MAX = 16

    /** Many times what one start or stop makes; the oldest are dropped. */
    private const val TASKS_MAX = 64

    private sealed interface Task {
        data class Tell(val change: ServerChange) : Task

        /** For [id], or for every extension when it is null. */
        data class CatchUp(val id: ExtensionId?) : Task

        data class WhenHeard(val done: CompletableDeferred<Unit>) : Task
    }

    private class Delivery(val change: ServerChange, val server: LiveServer?) {
        val event = Heard(change.event, server?.identity.takeIf { change.event == ServerEvent.STARTED })
        val done = CompletableDeferred<Unit>()
    }

    private val scope = guardedScope()
    private val tasks =
        Channel<Task>(TASKS_MAX, BufferOverflow.DROP_OLDEST) { dropped ->
            if (dropped is Task.WhenHeard) dropped.done.complete(Unit)
        }
    private val heard = HeardEvents { STORED_SERVER_EVENTS.open(ShizukuApplication.appContext) }
    private val listeners = ConcurrentHashMap<ExtensionId, Channel<Delivery>>()

    @Volatile private var working: Job? = null

    fun start(context: Context) {
        val app = context.applicationContext
        ShizukuStateMachine.addTransitionListener { from, to ->
            if (to.state == RUNNING) LabsReapply.expect()
            changeOf(from, to)?.let { offer(Task.Tell(it)) }
        }
        working = scope.launch {
            var underWay = emptyList<Delivery>()
            for (task in tasks) {
                underWay = underWay.filterNot { it.done.isCompleted }
                when (task) {
                    is Task.Tell -> underWay = underWay + tell(app, task.change)
                    is Task.CatchUp -> catchUp(app, task.id)
                    is Task.WhenHeard -> {
                        val awaited = underWay.map { it.done }
                        launch {
                            awaited.joinAll()
                            task.done.complete(Unit)
                        }
                    }
                }
            }
        }
        catchUpSoon()
    }

    private fun catchUpSoon() {
        val _ = scope.launch {
            delay(BINDER_GRACE_MS)
            offer(Task.CatchUp(null))
        }
    }

    /** Also after an install or an update of one that is on. */
    fun turnedOn(id: ExtensionId) = offer(Task.CatchUp(id))

    /** It starts over when it is turned on again. */
    fun turnedOff(id: ExtensionId) {
        heard.forget(id)
        // What still waits is not told, or it would come twice after the extension is turned on again.
        listeners.remove(id)?.cancel()
    }

    /** Returns when the extensions are done with every event up to now. */
    suspend fun awaitHeard() {
        if (working?.isActive != true) return
        val done = CompletableDeferred<Unit>()
        offer(Task.WhenHeard(done))
        done.await()
    }

    private fun offer(task: Task) {
        val _ = tasks.trySend(task)
    }

    private fun changeOf(from: ServerMoment, to: ServerMoment): ServerChange? {
        val event = serverEvent(from.state, to.state) ?: return null
        val isGone = !event.hasServer && event != ServerEvent.STARTING
        return ServerChange(event, from.state, to.byUser, willRestart = isGone && WatchdogService.willRestart())
    }

    private fun tell(context: Context, change: ServerChange): List<Delivery> {
        val hearing = extensions(context).filter { change.event in it.manifest.hooks.onServerChanged }
        if (hearing.isEmpty()) return emptyList()
        val server = if (change.event.hasServer) liveServer() else null
        return hearing.mapNotNull { deliver(context, it, change, server) }
    }

    private fun catchUp(context: Context, id: ExtensionId?) {
        val state = ShizukuStateMachine.get()
        for (extension in extensions(context).filter { id == null || it.manifest.id == id }) {
            val change = missed(state, heard.last(extension.manifest.id)) ?: continue
            if (change.event !in extension.manifest.hooks.onServerChanged) continue
            val _ = deliver(context, extension, change, if (change.event.hasServer) liveServer() else null)
        }
    }

    private fun extensions(context: Context): List<InstalledExtension> =
        if (!context.isUserUnlockedCompat()) emptyList()
        else ExtensionHost.store(context).listEffective().filter { it.enabled && !it.hidden }

    private fun deliver(
        context: Context,
        extension: InstalledExtension,
        change: ServerChange,
        server: LiveServer?,
    ): Delivery? {
        val id = extension.manifest.id
        if (!isNews(change.event, server?.identity, heard.last(id))) return null
        val delivery = Delivery(change, server)
        heard.waits(id, delivery.event)
        val isWaiting = listeners.computeIfAbsent(id) { listen(context, it) }.trySend(delivery).isSuccess
        // It was turned off just now.
        if (!isWaiting) heard.dropped(id, delivery.event)
        return delivery.takeIf { isWaiting }
    }

    private fun listen(context: Context, id: ExtensionId): Channel<Delivery> {
        val deliveries =
            Channel<Delivery>(WAITING_MAX, BufferOverflow.DROP_OLDEST) { dropped ->
                heard.dropped(id, dropped.event)
                dropped.done.complete(Unit)
            }
        scope.launch {
            for (delivery in deliveries) {
                // An extension may go by what the firewall does.
                if (delivery.change.event == ServerEvent.STARTED) LabsReapply.awaitPutBack()
                val arg = delivery.change.lua(delivery.server)
                ExtensionHost.tell(id, "on_server_changed", arg, context)
                heard.told(id, delivery.event)
                delivery.done.complete(Unit)
            }
        }
        return deliveries
    }

    private fun liveServer(): LiveServer? {
        val uid = runCatching { Shizuku.requireServer().uid }.getOrNull() ?: return null
        val pid = runShellCommand("pidof shizuku_server")?.trim()?.toIntOrNull()
        return LiveServer(uid, Build.VERSION.SDK_INT, pid?.let { "${EnvironmentUtils.getBootCount()}:$it" })
    }
}
