package moe.shizuku.manager.receiver

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class BootCompleteReceiverTest {
    @Test
    fun `the debugging switches are put back before the start, and not on the thread of the receiver`() {
        val threads = mutableListOf<Pair<String, Thread>>()
        runBlocking {
            putBackThenStart(
                putBack = { threads += "put back" to Thread.currentThread() },
                start = { threads += "start" to Thread.currentThread() },
            )
        }
        assertEquals(listOf("put back", "start"), threads.map { it.first })
        assertNotSame(Thread.currentThread(), threads.first().second)
        assertSame(Thread.currentThread(), threads.last().second)
    }
}
