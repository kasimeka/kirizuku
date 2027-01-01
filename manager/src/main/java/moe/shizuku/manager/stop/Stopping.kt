package moe.shizuku.manager.stop

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.serverTransact
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.start.askToStop
import moe.shizuku.manager.start.callOffStarts
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import rikka.shizuku.ShizukuManager
import rikka.shizuku.server.ServerConstants

internal sealed interface StopOutcome {
    data object Stopping : StopOutcome

    /** What hiding changed does not go back, so nothing was stopped: only a running kirizuku can still repair it. */
    data class HidingStuck(val signals: Set<Signal>) : StopOutcome
}

/** Without a shell another try would fail the same way: what is left stays on record for the next start. */
internal fun stopOutcome(unrestored: Set<Signal>, hasShell: Boolean): StopOutcome =
    if (unrestored.isEmpty() || !hasShell) StopOutcome.Stopping else StopOutcome.HidingStuck(unrestored)

/**
 * The one way to stop, however it was asked for. The mark comes first, as every part and every start asks it.
 *
 * Runs shell commands: not on main. Returns before the server is gone, which waits for the extensions that clean up.
 */
internal fun stopShizuku(context: Context, mark: StopMark, byUser: Boolean): StopOutcome {
    require(mark != StopMark.NONE) { "nothing to stop" }
    val app = context.applicationContext
    val before = ShizukuSettings.changeStopMark { maxOf(it, mark) }
    val outcome = stopOutcome(HidingWatchService.endAndRestore(app), hasShell = Hiding.shellAvailable())
    if (outcome is HidingStuck) {
        val _ = ShizukuSettings.changeStopMark { it.takenBack(set = maxOf(before, mark), before) }
        Background.settle(app)
        return outcome
    }
    callOffStarts(app, STOPPED_BY_USER)
    Background.settle(app)
    askToStop(byUser)
    if (mark == StopMark.HARAKIRI) {
        val _ = scope.launch { endWithoutServer(app) }
    }
    return StopOutcome.Stopping
}

/** Tells the server to go, and after Harakiri to end this app with it: only the shell may force-stop one. */
internal fun sendServerAway() {
    if (ShizukuSettings.getStopMark() != StopMark.HARAKIRI) {
        ShizukuManager.exit()
        return
    }
    val switches = switchesOffAfterStop()
    // This process is gone before the reply.
    val _ = runCatching {
        serverTransact(
            ServerConstants.BINDER_TRANSACTION_EXIT_WITH_MANAGER,
            {
                writeInt(if (switches.usbDebugging) 1 else 0)
                writeInt(if (switches.wirelessDebugging) 1 else 0)
            },
        ) {}
    }
}

/** The debugging switches that the settings turn off once Shizuku stopped. */
internal data class SwitchesOff(val usbDebugging: Boolean, val wirelessDebugging: Boolean)

internal fun switchesOffAfterStop(): SwitchesOff =
    SwitchesOff(
        usbDebugging = ShizukuSettings.getAutoDisableUsbDebugging(),
        // Ignored for Loopback, which would have to win the toggle all over again.
        wirelessDebugging = ShizukuSettings.getAutoDisableWirelessDebugging() && !ShizukuSettings.startsOverLoopback(),
    )

/**
 * With a server this process ends before the wait does. One that a called-off start still brings is sent away first.
 */
private suspend fun endWithoutServer(context: Context) {
    val _ =
        withTimeoutOrNull(SERVER_GONE_MAX) {
            ShizukuStateMachine.asFlow().first { it == STOPPED || it == CRASHED }
        }
    if (ShizukuSettings.getStopMark() != StopMark.HARAKIRI) return
    context.getSystemService(ActivityManager::class.java)?.appTasks?.forEach { it.finishAndRemoveTask() }
    context.notificationManager.cancelAll()
    // For the services and the tasks to be gone, or Android starts the process again for them.
    delay(SETTLED_AFTER)
    if (ShizukuSettings.getStopMark() == StopMark.HARAKIRI) Process.killProcess(Process.myPid())
}

/** A called-off start may bring its server for a minute, which then has to go. */
private val SERVER_GONE_MAX = 2.minutes

private val SETTLED_AFTER = 500.milliseconds

private val scope = guardedScope()
