package moe.shizuku.manager.stop

import moe.shizuku.manager.manage.Signal
import org.junit.Assert.assertEquals
import org.junit.Test

class StoppingTest {
    @Test
    fun `what hiding cannot put back holds a stop up only while a server could still do it`() {
        val vpn = setOf(Signal.VPN)
        assertEquals(
            listOf(
                Triple(emptySet<Signal>(), true, StopOutcome.Stopping),
                Triple(emptySet(), false, StopOutcome.Stopping),
                Triple(vpn, true, StopOutcome.HidingStuck(vpn)),
                Triple(vpn, false, StopOutcome.Stopping),
            ),
            listOf(emptySet<Signal>() to true, emptySet<Signal>() to false, vpn to true, vpn to false).map {
                (unrestored, hasShell) ->
                Triple(unrestored, hasShell, stopOutcome(unrestored, hasShell))
            },
        )
    }
}
