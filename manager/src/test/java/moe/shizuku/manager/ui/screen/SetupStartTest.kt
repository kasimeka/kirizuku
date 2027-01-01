package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.start.StartStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupStartTest {
    @Test
    fun `a start that waits for the user says so, and no other`() {
        val statuses = listOf(StartStatus.Idle, StartStatus.Starting, StartStatus.WaitingForWirelessDebugging)
        assertEquals(
            listOf(SetupStart.NO_SERVER, SetupStart.UNDER_WAY, SetupStart.WAITS_FOR_USER),
            statuses.map { SetupStart.of(it, running = false) },
        )
        assertEquals(SetupStart.SERVED, SetupStart.of(StartStatus.Succeeded, running = true))
    }
}
