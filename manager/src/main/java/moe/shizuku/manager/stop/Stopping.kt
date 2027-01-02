package moe.shizuku.manager.stop

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.RemoteException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingAccessibilityService
import moe.shizuku.manager.adb.AdbPairingService
import moe.shizuku.manager.authorization.UnknownToServerException
import moe.shizuku.manager.authorization.serverTransact
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.askToStop
import moe.shizuku.manager.start.callOffStarts
import moe.shizuku.manager.trial.Trials
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import rikka.shizuku.ShizukuManager
import rikka.shizuku.server.ServerConstants

internal sealed interface StopOutcome {
    data object Stopping : StopOutcome

    /** The user started Shizuku again before the server was asked to go. */
    data object Overtaken : StopOutcome

    /** What hiding changed does not go back, so nothing was stopped: only a running kirizuku can still repair it. */
    data class HidingStuck(val signals: Set<Signal>) : StopOutcome
}

/** Without a shell another try would fail the same way: what is left stays on record for the next start. */
internal fun stopOutcome(unrestored: Set<Signal>, hasShell: Boolean): StopOutcome =
    if (unrestored.isEmpty() || !hasShell) StopOutcome.Stopping else StopOutcome.HidingStuck(unrestored)

/** What a stop does to Android and the server. */
internal interface StopSteps {
    /** Returns what the mark was. */
    fun changeMark(next: (StopMark) -> StopMark): StopMark

    /** Neither running nor starting, nor known to have died. */
    fun isServerUnheardOf(): Boolean

    fun pauseBetweenLooks()

    /** Returns what would not go back. */
    fun putHidingBack(): Set<Signal>

    fun isServerThere(): Boolean

    fun callOffStarts()

    /** Ends the parts that the mark does not let run, and starts the others. */
    fun settle()

    /** What a start without a server turned on, which no server turns off as it goes. */
    fun turnOffWhatAStartLeft()

    /** What nobody would take back once the server is gone. */
    fun takeServerChangesBack()

    fun askServerToGo()

    /** Once no server is left that does it. */
    fun endApp()
}

/**
 * The mark comes first, as every part and every start asks it. It holds whatever server arrives meanwhile, until a
 * start of the user, which ends the stop where it is.
 */
internal fun stop(mark: StopMark, comeback: Comeback, steps: StopSteps): StopOutcome {
    require(mark != StopMark.NONE) { "nothing to stop" }
    return comeback.duringStop { hasServerCome ->
        val before = steps.changeMark { maxOf(it, mark) }
        steps.awaitServer()
        val outcome = stopOutcome(steps.putHidingBack(), hasShell = steps.isServerThere())
        val isStartWanted = steps.changeMark { it } == StopMark.NONE
        when {
            isStartWanted -> {
                steps.settle()
                return@duringStop StopOutcome.Overtaken
            }
            outcome is HidingStuck -> {
                val left = if (hasServerCome()) StopMark.NONE else before
                val _ = steps.changeMark { it.takenBack(set = maxOf(before, mark), left) }
                steps.settle()
            }
            else -> {
                steps.callOffStarts()
                steps.settle()
                steps.turnOffWhatAStartLeft()
                // Ending the parts takes a while, and the user may have asked for a start in it.
                if (steps.changeMark { it } == StopMark.NONE) {
                    steps.settle()
                    return@duringStop StopOutcome.Overtaken
                }
                steps.takeServerChangesBack()
                steps.askServerToGo()
                if (mark == StopMark.HARAKIRI) steps.endApp()
            }
        }
        outcome
    }
}

/** A server hands itself over a moment after this process starts, which may be for this stop. */
private fun StopSteps.awaitServer() {
    repeat(SERVER_LOOKS - 1) {
        if (!isServerUnheardOf()) return
        pauseBetweenLooks()
    }
    // The last look also tells the state machine.
    val _ = isServerUnheardOf()
}

private const val SERVER_LOOKS = 3
private const val SERVER_LOOK_PAUSE_MS = 500L

private const val START_END_LOOKS = 30
private const val START_END_PAUSE_MS = 100L

/**
 * The one way to stop, however it was asked for.
 *
 * Runs shell commands: not on main. Returns before the server is gone, which waits for the extensions that clean up.
 */
internal fun stopShizuku(context: Context, mark: StopMark, byUser: Boolean): StopOutcome =
    stop(mark, Background.comeback, AndroidStopSteps(context.applicationContext, byUser))

private class AndroidStopSteps(private val context: Context, private val byUser: Boolean) : StopSteps {
    override fun changeMark(next: (StopMark) -> StopMark): StopMark = ShizukuSettings.changeStopMark(next)

    override fun isServerUnheardOf(): Boolean =
        ShizukuStateMachine.get() == STOPPED && ShizukuStateMachine.update() == STOPPED

    override fun pauseBetweenLooks() = Thread.sleep(SERVER_LOOK_PAUSE_MS)

    override fun putHidingBack(): Set<Signal> = HidingWatchService.endAndRestore(context)

    override fun isServerThere(): Boolean = Hiding.shellAvailable()

    override fun callOffStarts() = callOffStarts(context, STOPPED_BY_USER)

    override fun settle() = Background.settle(context)

    override fun turnOffWhatAStartLeft() {
        // Taken whatever the state: kept, a later stop would turn off what the user turned on since.
        val wereLeftOn = AdbStartRun.takeSwitchesLeftOn()
        val state = ShizukuStateMachine.get()
        if (!wereLeftOn || (state != STOPPED && state != CRASHED)) return
        // One that is called off in the middle of a bounce writes the switch on once more as it ends.
        repeat(START_END_LOOKS) { if (AdbStartRun.inFlight) Thread.sleep(START_END_PAUSE_MS) }
        ShizukuStateMachine.disableDebuggingTogglesIfAsked()
    }

    override fun takeServerChangesBack() {
        NetworkHold.releaseForStop(context)
        val _ = Trials.end(context)
    }

    override fun askServerToGo() = askToStop(byUser)

    override fun endApp() {
        val _ = scope.launch { endWithoutServer(context) }
    }
}

/** Tells the server to go, and after Harakiri to end this app with it: only the shell may force-stop one. */
internal fun sendServerAway() {
    val last = LastWishes(endsManager = ShizukuSettings.getStopMark() == StopMark.HARAKIRI, switchesOffAfterStop())
    sendServerAway(last, exit = ShizukuManager::exit, exitAndEnd = ::exitAndEnd)
}

/** What a server does before it exits: there is nobody left to do it afterwards, or Android refuses them. */
internal data class LastWishes(val endsManager: Boolean, val switchesOff: SwitchesOff)

internal fun sendServerAway(last: LastWishes, exit: () -> Unit, exitAndEnd: (LastWishes) -> Unit) {
    try {
        exitAndEnd(last)
    } catch (_: UnknownToServerException) {
        // Left to this app then, as far as it can, once the server is gone.
        exit()
    } catch (_: RemoteException) {
        // The server was gone before the reply.
    }
}

private fun exitAndEnd(last: LastWishes) {
    serverTransact(
        ServerConstants.BINDER_TRANSACTION_EXIT_AND_END,
        {
            listOf(last.endsManager, last.switchesOff.usbDebugging, last.switchesOff.wirelessDebugging).forEach {
                writeInt(if (it) 1 else 0)
            }
        },
    ) {}
}

/** The debugging switches that the settings turn off once Shizuku stopped. */
internal data class SwitchesOff(val usbDebugging: Boolean, val wirelessDebugging: Boolean)

internal fun switchesOffAfterStop(): SwitchesOff =
    SwitchesOff(
            usbDebugging = ShizukuSettings.getAutoDisableUsbDebugging(),
            // Ignored for Loopback, which would have to win the toggle all over again.
            wirelessDebugging =
                ShizukuSettings.getAutoDisableWirelessDebugging() && !ShizukuSettings.startsOverLoopback(),
        )
        .whileStopped(ShizukuSettings.getStopMark())

/** Nothing once the user asked for a start, which needs the switches. */
internal fun SwitchesOff.whileStopped(mark: StopMark): SwitchesOff =
    if (mark == StopMark.NONE) SwitchesOff(usbDebugging = false, wirelessDebugging = false) else this

/**
 * The app leaves the screen at once. Its process waits for a server that a called-off start still brings, to send it
 * away; with a server running, that one ends the process before the wait does.
 */
internal suspend fun endWithoutServer(context: Context) {
    if (ShizukuSettings.getStopMark() != StopMark.HARAKIRI) return
    context.tasks().forEach { it.finishAndRemoveTask() }
    val _ =
        withTimeoutOrNull(SERVER_GONE_MAX) {
            ShizukuStateMachine.asFlow().first { it == STOPPED || it == CRASHED }
        }
    if (ShizukuSettings.getStopMark() != StopMark.HARAKIRI) return
    // The other services ended with the mark; Android delivers a pairing under way again to a process that was killed.
    context.stopService(Intent(context, AdbPairingService::class.java))
    AdbPairingAccessibilityService.turnOff()
    context.notificationManager.cancelAll()
    // For the services and the tasks to be gone, or Android starts the process again for them.
    delay(SETTLED_AFTER)
    // Opened again meanwhile, it is not ended under the user's hands: nothing runs in the background all the same.
    val isOver = ShizukuSettings.getStopMark() == StopMark.HARAKIRI && context.tasks().isEmpty()
    if (isOver) Process.killProcess(Process.myPid())
}

private fun Context.tasks(): List<ActivityManager.AppTask> =
    getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()

/** A called-off start may bring its server for a minute, which then has to go. */
private val SERVER_GONE_MAX = 2.minutes

private val SETTLED_AFTER = 500.milliseconds

private val scope = guardedScope()
