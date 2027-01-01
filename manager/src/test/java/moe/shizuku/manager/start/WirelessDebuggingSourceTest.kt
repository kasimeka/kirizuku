package moe.shizuku.manager.start

import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertTrue
import org.junit.Test

/** What only Android can run, told from its source. */
class WirelessDebuggingSourceTest {
    @Test
    fun `the server is never asked to turn off the Wireless debugging that it may run over`() {
        val bounce = sourceOf("WirelessDebuggingRequest", "awaitWifiAndAsk")
        assertTrue(bounce, "turnOff(" in bounce && "writeValue(context, 0" !in bounce)
        val off = sourceOf("WirelessDebuggingRequest", "turnOff")
        assertTrue(off, "endsServer = { true }" in off)
    }
}
