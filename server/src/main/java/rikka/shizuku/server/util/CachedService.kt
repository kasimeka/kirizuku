package rikka.shizuku.server.util

import android.os.IInterface
import kirizuku.log.Log
import kirizuku.log.ServerEvent

/**
 * A system service, asked for until it answers, re-fetched if its binder dies, and not retried once asking threw.
 */
class CachedService<T : Any>(
    private val ask: () -> T?,
    private val missing: (Throwable) -> ServerEvent,
    private val isAlive: (T) -> Boolean = ::defaultIsAlive,
) {

    private sealed interface State<out T> {
        data class Got<T>(val service: T) : State<T>

        data object Unasked : State<Nothing>

        data object Failed : State<Nothing>
    }

    @Volatile private var state: State<T> = State.Unasked

    fun get(): T? =
        when (val seen = state) {
            is State.Got -> if (isAlive(seen.service)) seen.service else synchronized(this) { refreshIfDeadLocked() }
            State.Failed -> null
            State.Unasked -> synchronized(this) { askLocked() }
        }

    fun invalidate() {
        synchronized(this) {
            if (state is State.Got) state = State.Unasked
        }
    }

    private fun refreshIfDeadLocked(): T? =
        when (val seen = state) {
            is State.Got ->
                if (isAlive(seen.service)) {
                    seen.service
                } else {
                    state = State.Unasked
                    askLocked()
                }
            State.Failed -> null
            State.Unasked -> askLocked()
        }

    private fun askLocked(): T? =
        when (val seen = state) {
            is State.Got -> seen.service
            State.Failed -> null
            State.Unasked ->
                try {
                    ask()?.also { state = State.Got(it) }
                } catch (
                    // Any failure to reach the service: it is not asked for again.
                    @Suppress("TooGenericExceptionCaught") tr: Throwable) {
                    // Before the record: writing it may ask this service whether the user has unlocked.
                    state = State.Failed
                    Log.event(missing(tr))
                    null
                }
        }
}

private fun <T : Any> defaultIsAlive(service: T): Boolean =
    if (service is IInterface) service.asBinder().isBinderAlive else true
