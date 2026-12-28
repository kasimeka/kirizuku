package moe.shizuku.manager.toolbox.accessibility

/**
 * How soon to look again at the pinned services. Something may take one away each time it is put back, and the two
 * would go on for ever: every restore that follows another doubles the gap.
 */
internal data class RestorePace(val restores: Int, val lastAtMs: Long) {
    fun afterRestore(nowMs: Long): RestorePace = RestorePace(if (isOver(nowMs)) 1 else restores + 1, nowMs)

    fun gapMs(nowMs: Long): Long =
        if (isOver(nowMs)) GAP_MS_MIN
        else (GAP_MS_MIN shl (restores - 1).coerceAtMost(DOUBLINGS_MAX)).coerceAtMost(GAP_MS_MAX)

    private fun isOver(nowMs: Long) = restores == 0 || nowMs - lastAtMs >= CALM_AFTER_MS

    companion object {
        val CALM = RestorePace(restores = 0, lastAtMs = 0)

        const val GAP_MS_MIN = 3_000L
        const val GAP_MS_MAX = 10 * 60_000L

        /** Longer than the longest gap, or a long fight would look like many short ones. */
        const val CALM_AFTER_MS = 2 * GAP_MS_MAX

        private const val DOUBLINGS_MAX = 10
    }
}
