package moe.shizuku.manager.manage

import java.util.concurrent.atomic.AtomicReference

/**
 * The last value this process wrote to a setting that Android 17 does not let it read. Android tells of every change
 * without who made it: the first after a write is the write's own, and the next one somebody else's.
 */
internal class OwnWrite {
    private data class Written(val isOn: Boolean, val atMs: Long, val isHeardOf: Boolean)

    private val written = AtomicReference<Written?>(null)

    val isOn: Boolean?
        get() = written.get()?.isOn

    /** [set] tells whether Android took [isOn]; one that it refused leaves what was written before. */
    fun write(isOn: Boolean, nowMs: Long, set: () -> Boolean): Boolean {
        // First, as its own news may be there before it returns.
        val before = written.get()
        // What was so already is no change, and Android tells of none.
        val next = Written(isOn, nowMs, isHeardOf = before?.isOn == isOn && before.isHeardOf)
        written.set(next)
        val isTaken = set()
        if (!isTaken) {
            val _ = written.updateAndGet { last ->
                when {
                    last === next -> before
                    // The news was of somebody else's change, as this one did not happen.
                    last == next.copy(isHeardOf = true) -> null
                    else -> last
                }
            }
        }
        return isTaken
    }

    fun settingChanged(nowMs: Long) {
        val _ = written.updateAndGet { last ->
            last?.takeIf { !it.isHeardOf && nowMs - it.atMs <= NEWS_MS_MAX }?.copy(isHeardOf = true)
        }
    }

    private companion object {
        /** Android holds news back for 10 s from an app that is not in front. */
        const val NEWS_MS_MAX = 12_000L
    }
}
