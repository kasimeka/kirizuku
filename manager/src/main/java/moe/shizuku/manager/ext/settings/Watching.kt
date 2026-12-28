package moe.shizuku.manager.ext.settings

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Watch<V>(val value: V, val job: Job)

/** Runs [watch] for each entry of the latest map. One that stays the same goes on, and none waits for another. */
internal suspend fun <K : Any, V> watchEach(wanted: Flow<Map<K, V>>, watch: suspend (K, V) -> Unit) = coroutineScope {
    val running = HashMap<K, Watch<V>>()
    wanted.collect { now ->
        val changed = running.filter { (key, watch) -> now[key] != watch.value }
        changed.forEach { (key, before) ->
            before.job.cancel()
            running.remove(key)
        }
        (now - running.keys).forEach { (key, value) ->
            val before = changed[key]?.job
            running[key] =
                Watch(
                    value,
                    launch {
                        before?.join()
                        watch(key, value)
                    },
                )
        }
    }
}

/** What [news] gives is only given once, so all of it is told, also when the watching ends meanwhile. */
internal suspend fun <T> tellNews(looks: ReceiveChannel<Unit>, news: () -> List<T>, tell: suspend (T) -> Unit) =
    looks.consumeEach {
        withContext(NonCancellable) { news().forEach { tell(it) } }
    }
