package moe.shizuku.manager.utils

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.channels.awaitClose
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
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.LabsReapply
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.grantLocalHotspotPermissionIfNeeded
import moe.shizuku.manager.start.grantWriteSecureSettingsIfNeeded
import rikka.shizuku.Shizuku

private val appContext = ShizukuApplication.appContext

fun ShizukuStateMachine.State.logged(): ServerState =
    when (this) {
        ShizukuStateMachine.State.STARTING -> ServerState.STARTING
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

    private fun change(input: ServerInput): Pair<State, State> =
        synchronized(this) {
            val old = moment
            val new = old.after(input, SystemClock.elapsedRealtime())
            moment = new
            if (old.state != new.state) transitionListeners.forEach { it(old, new) }
            old.state to new.state
        }

    internal fun tell(input: ServerInput) {
        val (oldState, newState) = change(input)
        if (oldState != newState) {
            Log.event(ServerStateChange(oldState.logged(), newState.logged()))
            if (newState == RUNNING) {
                ShizukuSettings.setManuallyStopped(false)
                ShizukuSettings.setServerRanSinceBoot(true)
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
            listeners.forEach { listener ->
                runCatching { listener(newState) }.onFailure { noteFailure(LISTENER_FAILED, it) }
            }
        }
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

            if (ShizukuSettings.getAutoDisableUsbDebugging()) {
                Settings.Global.putInt(appContext.contentResolver, Settings.Global.ADB_ENABLED, 0)
            }
            // Ignored for Loopback, which would have to win the toggle all over again.
            if (ShizukuSettings.getAutoDisableWirelessDebugging() && !ShizukuSettings.startsOverLoopback()) {
                Settings.Global.putInt(appContext.contentResolver, "adb_wifi_enabled", 0)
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
    fun isStopping(): Boolean = get().let { it == STOPPING || it == EXITING }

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
