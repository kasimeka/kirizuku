package moe.shizuku.manager.ext.settings

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchingTest {
    @Test
    fun `changes that were seen are all told, also when the watching ends meanwhile`() {
        val told = ConcurrentLinkedQueue<String>()
        runBlocking {
            withTimeout(5_000) {
                val looks = Channel<Unit>(Channel.CONFLATED)
                val isTelling = CompletableDeferred<Unit>()
                val goOn = CompletableDeferred<Unit>()
                val watching =
                    launch(Dispatchers.IO) {
                        tellNews(looks, { listOf("first", "second") }) {
                            isTelling.complete(Unit)
                            goOn.await()
                            told += it
                        }
                    }
                looks.send(Unit)
                isTelling.await()
                watching.cancel()
                goOn.complete(Unit)
                watching.join()
            }
        }
        assertEquals(listOf("first", "second"), told.toList())
    }

    @Test
    fun `an extension that begins to listen leaves the others alone`() = runBlocking {
        val begun = Channel<Pair<String, Job>>(Channel.UNLIMITED)
        withTimeout(5_000) {
            val wanted = MutableStateFlow(mapOf("a" to 1))
            val watching =
                launch(Dispatchers.IO) {
                    watchEach(wanted) { id, settings ->
                        begun.send("$id$settings" to currentCoroutineContext().job)
                        awaitCancellation()
                    }
                }
            val (_, first) = begun.receive()
            wanted.value = mapOf("a" to 1, "b" to 1)
            assertEquals("b1", begun.receive().first)
            assertFalse(first.isCancelled)

            wanted.value = mapOf("a" to 2, "b" to 1)
            assertEquals("a2", begun.receive().first)
            assertTrue(first.isCancelled)
            watching.cancelAndJoin()
        }
    }
}
