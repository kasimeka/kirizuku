package moe.shizuku.manager.utils

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ServerState
import moe.shizuku.manager.log.ServerStateChange
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.log.StateMachineWhat
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.LabsReapply
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.grantLocalHotspotPermissionIfNeeded
import moe.shizuku.manager.start.grantWriteSecureSettingsIfNeeded
import moe.shizuku.manager.start.letServerExit
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.stop.Background
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.switchesOffAfterStop
import moe.shizuku.manager.widget.redrawWidgets
import rikka.shizuku.Shizuku

private val appContext = ShizukuApplication.appContext

fun ShizukuStateMachine.State.logged(): ServerState =
    when (this) {
        ShizukuStateMachine.State.STARTING -> ServerState.STARTING
        ShizukuStateMachine.State.CALLED_OFF -> ServerState.CALLED_OFF
        ShizukuStateMachine.State.RUNNING -> ServerState.RUNNING
        ShizukuStateMachine.State.STOPPING -> ServerState.STOPPING
        ShizukuStateMachine.State.EXITING -> ServerState.EXITING
        ShizukuStateMachine.State.PORT_CLOSING -> ServerState.PORT_CLOSING
        ShizukuStateMachine.State.STOPPED -> ServerState.STOPPED
        ShizukuStateMachine.State.CRASHED -> ServerState.CRASHED
    }

private val afterStartScope = guardedScope()

private val LEAVING =
    setOf(
        ShizukuStateMachine.State.STOPPING,
        ShizukuStateMachine.State.EXITING,
        ShizukuStateMachine.State.PORT_CLOSING,
    )

object ShizukuStateMachine {

    enum class State {
        STARTING,

        /** Stopped during the start; the starter is out of reach, so a server may still come of it and is sent away. */
        CALLED_OFF,
        RUNNING,

        /** About to be told to exit, once the extensions that clean up are done; it still answers. */
        STOPPING,

        /** Told to exit. */
        EXITING,

        /** adbd restarts to close its TCP port, and may or may not take the server with it. */
        PORT_CLOSING,
        STOPPED,
        CRASHED,
    }

    @Volatile private var moment = ServerMoment(STOPPED, sinceMs = 0L, byUser = false)
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    private val transitionListeners = CopyOnWriteArrayList<(ServerMoment, ServerMoment) -> Unit>()
    private val untold = ArrayDeque<Pair<State, State>>()
    private var isTelling = false

    // After every field: a server that runs already is told of from here.
    init {
        Shizuku.addBinderReceivedListener({ tell(BinderArrived) }, IncludeCurrent)
        Shizuku.addBinderDeadListener({ tell(BinderDied) })
    }

    fun get(): State = moment.state

    /** Only while a list is in use: usage access is a real special-access grant. */
    private fun grantHidingAccessIfListsAreInUse() {
        if (!HidingLists.hasWorkToDo()) return
        HidingGrants.ensureQuietly()
    }

    /** [onTransition] is called in order and holds up the next change, so it only hands the news on. */
    internal fun addTransitionListener(onTransition: (ServerMoment, ServerMoment) -> Unit) {
        transitionListeners.add(onTransition)
    }

    private fun change(input: ServerInput): Pair<State, State> {
        val old = moment
        val new = old.after(input, SystemClock.elapsedRealtime())
        moment = new
        // With the change, not its news: a stop asked for in between would be forgotten.
        if (input is ServerInput.StopAsked) {
            val _ = ShizukuSettings.changeStopMark { maxOf(it, StopMark.STOP) }
        }
        if (new.state == RUNNING && old.state != RUNNING) Background.serverRuns(appContext)
        if (old.state != new.state) transitionListeners.forEach { it(old, new) }
        return old.state to new.state
    }

    /**
     * Whoever comes first tells every change there is, in order. Telling runs other code, so not under the lock; a
     * change made on another thread meanwhile, or by a listener, waits for its turn.
     */
    internal fun tell(input: ServerInput) {
        synchronized(this) {
            val change = change(input)
            if (change.first != change.second) untold.addLast(change)
            if (isTelling) return
            isTelling = true
        }
        while (true) {
            val (oldState, newState) =
                synchronized(this) { untold.removeFirstOrNull().also { isTelling = it != null } } ?: return
            runCatching { announce(oldState, newState) }.onFailure { noteFailure(LISTENER_FAILED, it) }
        }
    }

    private fun announce(oldState: State, newState: State) {
        Log.event(ServerStateChange(oldState.logged(), newState.logged()))
        if (newState == RUNNING) {
            ShizukuSettings.noteServerRan(liveServerKind())
            grantWriteSecureSettingsIfNeeded()
            // Android 17 asks for a different permission, leaving this one ungranted on a fresh install.
            grantLocalHotspotPermissionIfNeeded()
            grantHidingAccessIfListsAreInUse()
            // Blocks are platform state lost with the framework; the lists are ours to put back.
            LabsReapply.putBack()
            // The earliest the server's and the starter's records can be read, a failed start's among them.
            afterStartScope.launch { collectSpooledRecords() }
            runCatching { ShizukuReceiverStarter.onServerRunning(appContext) }
                .onFailure { noteFailure(QUEUED_START_DROP_FAILED, it) }
        }
        if (newState == STOPPING) letServerExit()
        if (newState == CALLED_OFF) {
            afterStartScope.launch {
                delay(STARTING_GRACE_MS)
                update()
            }
        }
        if (oldState in LEAVING && newState == STOPPED) {
            disableDebuggingTogglesIfAsked()
        }

        // The recorded transport is kept: a transient STOPPED mid-start would report a running server as Unknown.
        // The broadcast goes first and listeners are guarded, so none can cancel it (#80).
        when (newState) {
            RUNNING,
            STOPPED,
            CRASHED -> sendShizukuChangedBroadcast(newState)
            else -> Unit
        }
        tellEveryone(
            newState,
            redraw = {
                if (newState != STARTING) redrawWidgets(appContext, CoreSwitch.SERVICE)
            },
            listeners,
            onFailure = { noteFailure(LISTENER_FAILED, it) },
        )
    }

    // For automation apps (MacroDroid, Tasker).
    private fun sendShizukuChangedBroadcast(newState: State) {
        val status = if (newState == RUNNING) 1 else 0
        val intent =
            Intent("${appContext.packageName}.SHIZUKU_CHANGED").apply {
                putExtra("status", status)
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            }
        runCatching { appContext.sendBroadcast(intent) }
            .onSuccess { Log.event(StateMachineEvent(STATUS_BROADCAST_SENT, status = status)) }
            .onFailure { noteFailure(STATUS_BROADCAST_FAILED, it) }
    }

    private fun noteFailure(what: StateMachineWhat, error: Throwable) =
        Log.event(StateMachineEvent(what, error = ErrorClass.of(error)))

    /** From the transition, not the binder's death: [update] may notice that first. */
    private fun disableDebuggingTogglesIfAsked() {
        try {
            val granted = appContext.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            if (!granted) return

            val off = switchesOffAfterStop()
            if (off.usbDebugging) {
                val _ = appContext.writeGlobalSetting(Settings.Global.ADB_ENABLED, 0)
            }
            if (off.wirelessDebugging) {
                val _ = appContext.writeGlobalSetting("adb_wifi_enabled", 0)
            }
        } catch (e: SecurityException) {
            noteFailure(TOGGLES_OFF_FAILED, e)
        }
    }

    /** Null when not STARTING; tells a start under way from an abandoned one (see [STARTING_GRACE_MS]). */
    fun startingAgeMs(): Long? =
        moment.takeIf { it.state == STARTING }?.let { SystemClock.elapsedRealtime() - it.sinceMs }

    /** A failed ping does not end a start within [STARTING_GRACE_MS]; a failed start calls [markStartFailed]. */
    fun update(): State {
        tell(ServerInput.Polled(Shizuku.pingBinder()))
        val state = get()
        // Also for a server up before this process, or a revoked permission: no transition to hook.
        if (state == RUNNING) {
            grantWriteSecureSettingsIfNeeded()
            grantLocalHotspotPermissionIfNeeded()
            grantHidingAccessIfListsAreInUse()
        }
        return state
    }

    /**
     * The start is over: with a server after all, or without one. Not for a cancelled start, which another usually took
     * over.
     */
    fun markStartFailed(): State {
        tell(ServerInput.StartFailed(Shizuku.pingBinder()))
        return get()
    }

    /** Whether the server answers calls. */
    fun isRunning(): Boolean = get().let { it == RUNNING || it == STOPPING }

    /** Whether the server was told to stop. */
    fun isStopping(): Boolean = get().let { it == CALLED_OFF || it == STOPPING || it == EXITING }

    fun addListener(listener: (State) -> Unit) {
        listeners.add(listener)
        listener(get())
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }

    fun asFlow(): Flow<State> = callbackFlow {
        val listener: (State) -> Unit = { trySend(it).isSuccess }
        addListener(listener)
        awaitClose { removeListener(listener) }
    }
}
