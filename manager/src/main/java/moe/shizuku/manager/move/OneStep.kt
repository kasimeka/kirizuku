package moe.shizuku.manager.move

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Does one step at a time. The end of a step is told once the next can begin, which may be from [onEnd] itself. */
internal class OneStep<E>(
    private val scope: CoroutineScope,
    /** Held while a step begins or its end is told. */
    private val lock: Any,
    private val onEnd: (E) -> Unit,
) {
    private var working: Job? = null

    /** Nothing when one is under way. */
    fun begin(step: suspend () -> E) =
        synchronized(lock) {
            if (working?.isActive != true) {
                working = scope.launch {
                    val end = step()
                    synchronized(lock) {
                        working = null
                        onEnd(end)
                    }
                }
            }
        }
}
