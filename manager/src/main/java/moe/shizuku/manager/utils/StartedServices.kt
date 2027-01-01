package moe.shizuku.manager.utils

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.util.concurrent.ConcurrentHashMap

/**
 * Android crashes an app that ends a service between asking for it in the foreground and its showing a notification. An
 * end that comes in between is kept until the service has started.
 */
internal class PendingStarts<K : Any> {
    private enum class Wanted {
        TO_RUN,
        TO_END,
    }

    private val starting = ConcurrentHashMap<K, Wanted>()

    fun asked(service: K) {
        starting[service] = Wanted.TO_RUN
    }

    /** Android did not take the start, or the service could not come to the front. */
    fun gaveUp(service: K) {
        val _ = starting.remove(service)
    }

    /** Whether it may be ended now; otherwise it ends once it has started. */
    fun mayEnd(service: K): Boolean = starting.computeIfPresent(service) { _, _ -> Wanted.TO_END } == null

    /** Whether it ended: [end] is false when Android has one more start of it on the way, which then asks again. */
    fun ended(service: K, end: () -> Boolean): Boolean {
        if (starting.remove(service, Wanted.TO_RUN) || !starting.containsKey(service)) return false
        val isOver = end()
        if (isOver) {
            val _ = starting.remove(service, Wanted.TO_END)
        }
        return isOver
    }
}

private val pending = PendingStarts<Class<out Service>>()

/** Null when Android does not find it, as before the first unlock. */
internal fun Context.startInFront(service: Class<out Service>): ComponentName? {
    pending.asked(service)
    var component: ComponentName? = null
    try {
        component = startForegroundService(Intent(this, service))
    } finally {
        if (component == null) pending.gaveUp(service)
    }
    return component
}

internal fun Context.endService(service: Class<out Service>) {
    if (pending.mayEnd(service)) {
        val _ = runCatching { stopService(Intent(this, service)) }
    }
}

/** For the start command of a service that [startInFront] starts, once it shows its notification. */
internal fun Service.endIfAsked(startId: Int): Boolean = pending.ended(javaClass) { stopSelfResult(startId) }

/** For one that could not come to the front. */
internal fun Service.giveUp() {
    pending.gaveUp(javaClass)
    stopSelf()
}
