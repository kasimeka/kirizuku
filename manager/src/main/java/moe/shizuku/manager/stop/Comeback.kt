package moe.shizuku.manager.stop

import java.util.concurrent.atomic.AtomicBoolean

/** When the parts come back. Each function answers whether they are to be started now; [endStop] whether one ended. */
internal class Comeback(private val endStop: () -> Boolean) {
    /** A start was asked for after a stop. Android may refuse the services until the server is there. */
    private val isComingBack = AtomicBoolean(false)

    private var isStopping = false
    private var hasServerCome = false

    private val turn = Any()

    /** The user ends the stop. */
    fun onStartWanted(): Boolean = endStop().also { ended -> if (ended) isComingBack.set(true) }

    /** A server that is there all the same ends it too, unless it came [duringStop]: then it is the next to go. */
    @Synchronized
    fun onServerRuns(): Boolean {
        if (isStopping) {
            hasServerCome = true
            return false
        }
        return endStop() or isComingBack.getAndSet(false)
    }

    /**
     * Runs [stop], from before its mark until the server is asked to go; it can ask whether one came meanwhile. One at
     * a time: each puts back the mark that it found when it fails, which must not be that of another one under way.
     */
    fun <T> duringStop(stop: (hasServerCome: () -> Boolean) -> T): T =
        synchronized(turn) {
            synchronized(this) {
                hasServerCome = false
                isStopping = true
            }
            try {
                stop { synchronized(this) { hasServerCome } }
            } finally {
                synchronized(this) { isStopping = false }
            }
        }
}
