package moe.shizuku.manager.utils

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.TemporaryGrants
import moe.shizuku.manager.ktx.isUserUnlockedCompat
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
import moe.shizuku.manager.start.StartConfigPolicy
import moe.shizuku.manager.start.applyAdbWithoutDeveloperOptions
import moe.shizuku.manager.start.grantLocalHotspotPermissionIfNeeded
import moe.shizuku.manager.start.grantWriteSecureSettingsIfNeeded
import moe.shizuku.manager.start.liveAdbEnvironment
import moe.shizuku.manager.start.writeGlobalSetting
import rikka.shizuku.Shizuku

private val appContext = ShizukuApplication.appContext

fun ShizukuStateMachine.State.logged(): ServerState =
    when (this) {
        ShizukuStateMachine.State.STARTING -> ServerState.STARTING
        ShizukuStateMachine.State.RUNNING -> ServerState.RUNNING
        ShizukuStateMachine.State.STOPPING -> ServerState.STOPPING
        ShizukuStateMachine.State.STOPPED -> ServerState.STOPPED
        ShizukuStateMachine.State.CRASHED -> ServerState.CRASHED
    }

private val afterStartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

object ShizukuStateMachine {

    enum class State {
        STARTING,
        RUNNING,
        STOPPING,
        STOPPED,
        CRASHED,
    }

    /** Matches `Starter.waitForBinder`, so a poll does not contradict a start still being waited on. */
    const val STARTING_GRACE_MS = 60_000L

    private var state = AtomicReference<State>(STOPPED)

    @Volatile private var startingSince = 0L
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    init {
        Shizuku.addBinderReceivedListener({ set(RUNNING) }, IncludeCurrent)
        Shizuku.addBinderDeadListener({ setDead() })
    }

    fun get(): State = state.get()

    /** Only while a list is in use: usage access is a real special-access grant. */
    private fun grantHidingAccessIfListsAreInUse() {
        if (!HidingLists.hasWorkToDo()) return
        HidingGrants.ensureQuietly()
    }

    private fun transition(transform: (State) -> State) {
        val oldState = state.getAndUpdate(transform)
        val newState = transform(oldState)
        if (oldState != newState) {
            Log.event(ServerStateChange(oldState.logged(), newState.logged()))
            if (newState == STARTING) startingSince = SystemClock.elapsedRealtime()
            if (newState == RUNNING) {
                ShizukuSettings.setManuallyStopped(false)
                ShizukuSettings.setServerRanSinceBoot(true)
                grantWriteSecureSettingsIfNeeded()
                afterStartScope.launch { TemporaryGrants.sweepExpired(appContext) }
                // Android 17 asks for a different permission, leaving this one ungranted on a fresh install.
                grantLocalHotspotPermissionIfNeeded()
                grantHidingAccessIfListsAreInUse()
                // Blocks are platform state lost with the framework; the lists are ours to put back.
                LabsReapply.putBack()
                // The earliest the server's and the starter's records can be read, a failed start's among them.
                afterStartScope.launch { collectSpooledRecords() }
                runCatching { ShizukuReceiverStarter.onServerRunning(appContext) }
                    .onFailure { noteFailure(QUEUED_START_DROP_FAILED, it) }
                // Not for a server already up at process start: that would keep undoing the user's changes.
                if (oldState == STARTING) {
                    disableDebuggingTogglesAfterStartIfAsked()
                }
            }
            if (oldState == STOPPING && newState == STOPPED) {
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

    fun set(newState: State) = transition { newState }

    fun setDead() = transition {
        when (it) {
            RUNNING -> CRASHED
            STOPPING -> STOPPED
            else -> it
        }
    }

    /** From the transition, not [setDead]: [update] may notice the death first. */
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

    /** Off the main thread: writes may fall back to the server, which blocks. */
    private fun disableDebuggingTogglesAfterStartIfAsked() {
        // Its default, held back until a start shows pairing no longer needs Developer options.
        if (ShizukuSettings.adbWithoutDeveloperOptionsUnset()) {
            ShizukuSettings.setAdbWithoutDeveloperOptions(appContext, true)
        }
        val norm =
            StartConfigPolicy.normalize(
                StartConfigPolicy.Config(
                    method = StartConfigPolicy.TransportMethod.of(ShizukuSettings.getStartMethod()),
                    tcpMode = ShizukuSettings.getTcpMode(),
                    autoDisableUsb = ShizukuSettings.getAutoDisableUsbDebugging(),
                    autoDisableUsbAfterStart = ShizukuSettings.getAutoDisableUsbDebuggingAfterStart(),
                    autoDisableWireless = ShizukuSettings.getAutoDisableWirelessDebugging(),
                    autoDisableWirelessAfterStart = ShizukuSettings.getAutoDisableWirelessDebuggingAfterStart(),
                )
            )
        val usb = usbOffAfterStart(norm)
        val wireless = norm.autoDisableWireless && norm.autoDisableWirelessAfterStart
        val developer =
            ShizukuSettings.getAdbWithoutDeveloperOptions() && ShizukuSettings.getAdbWithoutDeveloperOptionsAfterStart()
        if (!usb && !wireless && !developer) return

        afterStartScope.launch { disableDebuggingToggles(usb = usb, wireless = wireless, developer = developer) }
    }

    private fun usbOffAfterStart(norm: StartConfigPolicy.Config): Boolean =
        when (
            StartConfigPolicy.usbAfterStart(norm, appContext.liveAdbEnvironment(), appContext.isUserUnlockedCompat())
        ) {
            LEAVE -> false
            TURN_OFF -> true
            KEEP_ONLY_SWITCH -> {
                Log.event(StateMachineEvent(USB_LEFT_ON_ONLY_SWITCH))
                false
            }
            KEEP_UNTIL_UNLOCK -> {
                Log.event(StateMachineEvent(USB_LEFT_ON_UNTIL_UNLOCK))
                false
            }
        }

    // Server binder calls rethrow anything, and the scope has no handler.
    @Suppress("TooGenericExceptionCaught")
    private fun disableDebuggingToggles(usb: Boolean, wireless: Boolean, developer: Boolean) {
        try {
            // Developer options first: that keeps the active transports on for the two below to judge.
            if (developer && !applyAdbWithoutDeveloperOptions(appContext)) {
                Log.event(StateMachineEvent(DEVELOPER_OPTIONS_HIDE_FAILED))
            }
            if (usb && !appContext.writeGlobalSetting(Settings.Global.ADB_ENABLED, 0)) {
                Log.event(StateMachineEvent(USB_OFF_FAILED))
            }
            if (wireless && !appContext.writeGlobalSetting("adb_wifi_enabled", 0)) {
                Log.event(StateMachineEvent(WIRELESS_OFF_FAILED))
            }
        } catch (e: Exception) {
            noteFailure(TOGGLES_OFF_FAILED, e)
        }
    }

    /** Null when not STARTING; tells a start under way from an abandoned one (see [STARTING_GRACE_MS]). */
    fun startingAgeMs(): Long? = if (state.get() == STARTING) SystemClock.elapsedRealtime() - startingSince else null

    /** A failed ping does not end a start within [STARTING_GRACE_MS]; a failed start calls [markStartFailed]. */
    fun update(): State {
        val alive = Shizuku.pingBinder()
        val state = resolvePolledState(get(), alive, startingAgeMs(), STARTING_GRACE_MS)
        if (state != get()) set(state)
        // Also for a server up before this process, or a revoked permission: no transition to hook.
        if (state == RUNNING) {
            grantWriteSecureSettingsIfNeeded()
            grantLocalHotspotPermissionIfNeeded()
            grantHidingAccessIfListsAreInUse()
            afterStartScope.launch { TemporaryGrants.sweepExpired(appContext) }
        }
        return state
    }

    /** STOPPED unless the server is up after all. Not for a cancelled start, which another usually took over. */
    fun markStartFailed(): State {
        val resolved = if (Shizuku.pingBinder()) State.RUNNING else State.STOPPED
        set(resolved)
        return resolved
    }

    fun isRunning(): Boolean {
        return get() == RUNNING
    }

    fun addListener(listener: (State) -> Unit) {
        listeners.add(listener)
        listener(state.get())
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
