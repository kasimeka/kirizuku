package moe.shizuku.manager.service

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * The deaths the watchdog should not react to.
 *
 * Replacing a running server is our own doing, but the old binder dying on the way out looks from the watchdog's side
 * exactly like a server that fell over, so a deliberate restart used to be answered with a crash notification and a
 * second start racing the one the user asked for. Anything about to bring a running server down marks the death as
 * expected here, and the watchdog consumes that mark instead of reacting to it.
 *
 * The mark carries a deadline because the event it is waiting for is not guaranteed to arrive: a start that never gets
 * far enough to kill the old binder would otherwise leave the watchdog deaf until the next reboot. A mark read after
 * its window is dropped rather than honoured.
 */
object WatchdogGuard {

    private const val WINDOW_MS = 30_000L

    private val deadline = AtomicLong(0L)

    /**
     * Set by ACTION_SHUTDOWN, and never cleared: a shutdown does not call off, and a power-down that takes its time
     * would outlast any window a mark could carry.
     */
    private val shuttingDown = AtomicBoolean(false)

    /**
     * Whether a forced start has a server to bring down, so that the next death is its own: one the state machine sees
     * running, or whose binder still answers. The watchdog reacts only to a running server's death (RUNNING to
     * CRASHED), so with none running there is no death to expect. A mark set then, by the watchdog's own restart after
     * a death, swallowed the new server's next real one: a roam's, a second after it came up.
     */
    fun replacesServer(state: ShizukuStateMachine.State, binderAlive: Boolean): Boolean =
        state == ShizukuStateMachine.State.RUNNING || binderAlive

    /** Marks the server's death, or its replacement, as expected. */
    fun expectDeath() {
        deadline.set(SystemClock.elapsedRealtime() + WINDOW_MS)
    }

    /**
     * Drops the mark once a start has settled: the death it was set for is behind it by then. A mark left over from a
     * start whose replaced server went down while it was still starting (and so never read as a crash) would otherwise
     * swallow the next real crash inside its window.
     */
    fun startSettled() {
        deadline.set(0L)
    }

    /** Whether a death is expected right now. */
    fun isExpectingDeath(): Boolean {
        val at = deadline.get()
        return at != 0L && SystemClock.elapsedRealtime() <= at
    }

    /**
     * Answers once for the death that was expected, and drops the mark either way: a death that arrives after the
     * window is a real one, not the one this was set for.
     */
    fun consumeExpectedDeath(): Boolean {
        val at = deadline.getAndSet(0L)
        return at != 0L && SystemClock.elapsedRealtime() <= at
    }

    /**
     * The device is restarting or turning off. The server goes down with it, which from the watchdog's side looks
     * exactly like a crash; nothing that happens after this point in the process is one.
     */
    fun shutdownStarted() {
        shuttingDown.set(true)
    }

    /**
     * A start with Root failed, and nobody asked for another start since. The watchdog would put the root manager's
     * question on the screen again, or switch debugging on for the default method, and take the reason off Home.
     * Stored, as any app's request for the binder can start this process anew.
     */
    fun rootFailed() = ShizukuSettings.setRootNotGiven(true)

    /** Somebody asked for a start, or a server is there. */
    fun startWanted() = ShizukuSettings.setRootNotGiven(false)

    fun isRootNotGiven(): Boolean = ShizukuSettings.isRootNotGiven()

    /** Whether the device has been on its way down since this process started. */
    fun isShuttingDown(): Boolean = shuttingDown.get()
}
