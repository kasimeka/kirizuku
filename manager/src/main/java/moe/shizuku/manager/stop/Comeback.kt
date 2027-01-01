package moe.shizuku.manager.stop

import java.util.concurrent.atomic.AtomicBoolean

/** When the parts come back. Each function answers whether they are to be started now; [endStop] whether one ended. */
internal class Comeback(private val endStop: () -> Boolean) {
    /** A start was asked for after a stop. Android may refuse the services until the server is there. */
    private val isComingBack = AtomicBoolean(false)

    /** The user ends the stop. */
    fun onStartWanted(): Boolean = endStop().also { ended -> if (ended) isComingBack.set(true) }

    /** A server that is there all the same ends it too. */
    fun onServerRuns(): Boolean = endStop() or isComingBack.getAndSet(false)
}
