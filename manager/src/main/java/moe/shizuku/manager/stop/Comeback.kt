package moe.shizuku.manager.stop

import java.util.concurrent.atomic.AtomicBoolean

/** When the parts come back. Each function answers whether they are to be started now; [endStop] whether one ended. */
internal class Comeback(private val endStop: () -> Boolean) {
    /** A start was asked for after a stop. Android may refuse the services until the server is there. */
    private val isComingBack = AtomicBoolean(false)

    private var stopsUnderWay = 0
    private var hasServerCome = false

    /** The user ends the stop. */
    fun onStartWanted(): Boolean = endStop().also { ended -> if (ended) isComingBack.set(true) }

    /** A server that is there all the same ends it too, unless it came [duringStop]: then it is the next to go. */
    @Synchronized
    fun onServerRuns(): Boolean {
        if (stopsUnderWay > 0) {
            hasServerCome = true
            return false
        }
        return endStop() or isComingBack.getAndSet(false)
    }

    /** Runs [stop], from before its mark until the server is asked to go; it can ask whether one came meanwhile. */
    fun <T> duringStop(stop: (hasServerCome: () -> Boolean) -> T): T {
        synchronized(this) {
            if (stopsUnderWay == 0) hasServerCome = false
            stopsUnderWay++
        }
        return try {
            stop { synchronized(this) { hasServerCome } }
        } finally {
            synchronized(this) { stopsUnderWay-- }
        }
    }
}
