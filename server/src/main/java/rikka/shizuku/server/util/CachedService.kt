package rikka.shizuku.server.util

import kirizuku.log.Log
import kirizuku.log.ServerEvent

/** A system service, asked for until it answers, and not again once asking for it threw. */
internal class CachedService<T : Any>(private val ask: () -> T?, private val missing: (Throwable) -> ServerEvent) {

    private sealed interface State<out T> {
        data class Got<T>(val service: T) : State<T>

        data object Unasked : State<Nothing>

        data object Failed : State<Nothing>
    }

    @Volatile private var state: State<T> = Unasked

    fun get(): T? =
        when (val seen = state) {
            is Got -> seen.service
            Failed -> null
            Unasked -> synchronized(this) { askLocked() }
        }

    private fun askLocked(): T? =
        when (val seen = state) {
            is Got -> seen.service
            Failed -> null
            Unasked ->
                try {
                    ask()?.also { state = State.Got(it) }
                } catch (
                    // Any failure to reach the service: it is not asked for again.
                    @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                    // Before the record: writing it may ask this service whether the user has unlocked.
                    state = Failed
                    Log.event(missing(tr))
                    null
                }
        }
}
