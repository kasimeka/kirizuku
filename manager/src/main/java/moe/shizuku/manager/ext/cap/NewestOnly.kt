package moe.shizuku.manager.ext.cap

import java.util.concurrent.atomic.AtomicReference

/** Hands over with [post] at most one [T] at a time, the newest, however many are given meanwhile. */
internal class NewestOnly<T : Any>(private val post: (() -> Unit) -> Unit, private val show: (T) -> Unit) {
    private val waiting = AtomicReference<T?>()

    fun give(value: T) {
        if (waiting.getAndSet(value) == null) post { waiting.getAndSet(null)?.let(show) }
    }
}
