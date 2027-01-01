package moe.shizuku.manager.receiver

import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import org.junit.Assert.assertEquals
import org.junit.Test

class NotifRestoreTest {
    @Test
    fun `a swiped notification comes back while it is true, also where a start waits for its turn`() {
        val waiting = setOf(WorkerState.AWAITING_WIFI, WorkerState.AWAITING_RETRY, WorkerState.WATCHING_UNTIL_UNLOCK)
        assertEquals(waiting, WorkerState.entries.filter { it.stillStands(isStartRunning = false) }.toSet())
        assertEquals(
            WorkerState.entries - WorkerState.STOPPED,
            WorkerState.entries.filter { it.stillStands(isStartRunning = true) },
        )
    }
}
