package moe.shizuku.manager.start

import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalledOffStartTest {
    @Test
    fun `a read that times out after its start was called off is no failure of it`() {
        val begun = CountDownLatch(1)
        val isCancelled = CountDownLatch(1)
        val seen = CompletableDeferred<CancellationException?>()
        runBlocking {
            val start =
                launch(Dispatchers.IO) {
                    begun.countDown()
                    isCancelled.await()
                    seen.complete(SocketTimeoutException().asCancellation())
                }
            begun.await()
            start.cancel()
            isCancelled.countDown()
            assertTrue("${seen.await()?.cause}", seen.await()?.cause is SocketTimeoutException)
        }
    }

    @Test
    fun `a read that times out in a start that goes on is its failure`() = runBlocking {
        assertEquals(null, SocketTimeoutException().asCancellation())
    }
}
