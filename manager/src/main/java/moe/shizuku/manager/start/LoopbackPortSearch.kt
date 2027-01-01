package moe.shizuku.manager.start

import moe.shizuku.manager.utils.DebugSwitchState

/**
 * How a Loopback start finds adbd on the TCP port while it asks for wireless debugging with no Wi-Fi.
 *
 * Requesting wireless debugging makes Android start and stop adbd until it settles: either with the setting at 1 and
 * adbd up, listening on the TCP port with USB debugging off (what the start wants), or with the setting at 1 and adbd
 * stopped, which nothing brings back (the request only writes over a 0) until the setting is bounced. The request also
 * keeps the ADB service busy, and that is the service adbd asks to approve a connection's key, so kirizuku stops
 * requesting before it connects, and the port has to still answer once it has: the adbd that answered may have been one
 * the race was about to stop.
 *
 * The start's shell feeds a [Tick] every [TICK_MS] and performs the [Effect] that comes back.
 */
sealed interface LoopbackPortSearch {
    /**
     * Requesting wireless debugging until adbd answers on the TCP port. [onWithoutAdbdSince] is when the setting began
     * reading 1, or hidden by Android, with nothing answering, if it does.
     */
    data class AwaitingAdbd(val onWithoutAdbdSince: Long? = null) : LoopbackPortSearch

    /**
     * adbd answered and kirizuku stopped requesting wireless debugging at [since]; adbd has to answer again [STEADY_MS]
     * later.
     */
    data class VerifyingAdbd(val since: Long) : LoopbackPortSearch

    /** adbd kept answering after kirizuku stopped requesting wireless debugging: connect to it. */
    data object AdbdReady : LoopbackPortSearch

    /**
     * adbd went away once kirizuku stopped requesting wireless debugging: this search is over, and the next one
     * requests it again.
     */
    data object AdbdLost : LoopbackPortSearch

    /** What the shell sees at [now] (elapsed realtime, ms). */
    data class Tick(val now: Long, val portAnswers: Boolean, val switch: DebugSwitchState)

    enum class Effect {
        /** Write the setting 0, then 1: AdbDebuggingManager is asked again, and AdbService starts adbd again. */
        BOUNCE,

        /** Stop requesting wireless debugging (and the wireless search with it). */
        STOP_REQUESTING,
    }

    data class Step(val next: LoopbackPortSearch, val effect: Effect? = null)

    companion object {
        const val TICK_MS = 500L

        /** How long the setting may read 1 with nothing answering before it is bounced. */
        const val STUCK_ON_WITHOUT_ADBD_MS = 2_000L

        /** The same where Android hides the setting: it may still be 0, and adbd needs longer to come up then. */
        const val MAYBE_STUCK_MS = 10_000L

        /** How long the port has to keep answering once kirizuku stops requesting wireless debugging. */
        const val STEADY_MS = 1_000L

        val start: LoopbackPortSearch = AwaitingAdbd()

        /** The one transition function. A tick after [AdbdReady] or [AdbdLost] is a bug in the shell. */
        fun step(state: LoopbackPortSearch, tick: Tick): Step =
            when (state) {
                is AwaitingAdbd ->
                    when {
                        tick.portAnswers -> Step(VerifyingAdbd(tick.now), STOP_REQUESTING)
                        tick.switch == OFF -> Step(AwaitingAdbd())
                        else -> {
                            val since = state.onWithoutAdbdSince ?: tick.now
                            val limitMs = if (tick.switch == ON) STUCK_ON_WITHOUT_ADBD_MS else MAYBE_STUCK_MS
                            if (tick.now - since >= limitMs) Step(AwaitingAdbd(), BOUNCE) else Step(AwaitingAdbd(since))
                        }
                    }
                is VerifyingAdbd ->
                    when {
                        tick.now - state.since < STEADY_MS -> Step(state)
                        tick.portAnswers -> Step(AdbdReady)
                        else -> Step(AdbdLost)
                    }
                AdbdReady,
                AdbdLost -> error("Loopback port search: $tick after $state")
            }
    }
}
