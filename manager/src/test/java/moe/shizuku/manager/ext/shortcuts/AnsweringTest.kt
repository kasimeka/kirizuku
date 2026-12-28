package moe.shizuku.manager.ext.shortcuts

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class AnsweringTest {
    @Test
    fun `a slow one drops its own presses and nobody else's`() = runBlocking {
        val answered = ConcurrentLinkedQueue<String>()
        val scope = CoroutineScope(Dispatchers.IO)
        val answering = Answering<String>(scope)
        val slow = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            answering.offer("slow") {
                slow.await()
                answered += "slow 1"
            }
            answering.offer("slow") { answered += "slow 2" }
            val quick = CompletableDeferred<Unit>()
            answering.offer("quick") {
                answered += "quick"
                quick.complete(Unit)
            }
            quick.await()
            slow.complete(Unit)
            scope.coroutineContext.job.children.toList().joinAll()
            answering.offer("slow") { answered += "slow 3" }
            scope.coroutineContext.job.children.toList().joinAll()
        }
        assertEquals(listOf("quick", "slow 1", "slow 3"), answered.toList())
    }
}
