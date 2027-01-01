package moe.shizuku.manager.utils

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.asContextElement

/**
 * What the user allowed over ADB only, and so must not be done by a server that runs as root and came since. It holds
 * for the thread that does it, as such a server can come between any two steps.
 */
internal object WithoutRoot {
    private val held = ThreadLocal<Boolean>()

    val holds: Boolean
        get() = held.get() == true

    fun <T> hold(isHeld: Boolean, work: () -> T): T {
        val before = held.get()
        held.set(isHeld)
        return try {
            work()
        } finally {
            held.set(before)
        }
    }

    /** [work] for another thread, where the same holds as on this one. */
    fun carried(work: () -> Unit): () -> Unit {
        val isHeld = holds
        return { hold(isHeld, work) }
    }

    /** For a coroutine, which may go on with another thread. */
    fun element(): CoroutineContext = held.asContextElement(holds)

    /** Asked in the process itself: whatever server it came from, it knows who it is. */
    fun command(command: String): String = if (holds) "if [ \"$(id -u)\" = 0 ]; then exit 1; fi\n$command" else command
}
