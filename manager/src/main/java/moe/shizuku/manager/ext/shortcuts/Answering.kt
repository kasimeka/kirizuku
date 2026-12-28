package moe.shizuku.manager.ext.shortcuts

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Each of [K] answers one thing at a time and by itself; what comes to it meanwhile is dropped. */
internal class Answering<K : Any>(private val scope: CoroutineScope) {
    private val busy = ConcurrentHashMap.newKeySet<K>()

    fun offer(who: K, answer: suspend () -> Unit) {
        if (!busy.add(who)) return
        scope
            .launch { answer() }
            .invokeOnCompletion {
                val _ = busy.remove(who)
            }
    }
}
