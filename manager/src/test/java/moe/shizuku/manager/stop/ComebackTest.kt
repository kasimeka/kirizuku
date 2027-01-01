package moe.shizuku.manager.stop

import org.junit.Assert.assertEquals
import org.junit.Test

class ComebackTest {
    private var isStopped = true
    private val comeback = Comeback(endStop = { isStopped.also { isStopped = false } })

    @Test
    fun `a server that came by itself brings the parts back once`() {
        assertEquals(listOf(true, false), List(2) { comeback.onServerRuns() })
    }

    @Test
    fun `after a start that ended a stop the server brings back what Android refused`() {
        assertEquals(listOf(true, false), List(2) { comeback.onStartWanted() })
        assertEquals(listOf(true, false), List(2) { comeback.onServerRuns() })
    }

    @Test
    fun `nothing comes back where nothing was stopped`() {
        isStopped = false
        assertEquals(listOf(false, false), listOf(comeback.onStartWanted(), comeback.onServerRuns()))
    }
}
