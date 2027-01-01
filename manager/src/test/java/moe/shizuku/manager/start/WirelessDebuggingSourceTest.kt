package moe.shizuku.manager.start

import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What only Android can run, told from its source. */
class WirelessDebuggingSourceTest {
    @Test
    fun `the server is never asked to turn off the Wireless debugging that it may run over`() {
        val bounces =
            listOf(
                sourceOf("WirelessDebuggingRequest", "awaitWifiAndAsk"),
                sourceOf("AdbStartRun", "bounceWirelessDebugging"),
            )
        bounces.forEach { bounce -> assertTrue(bounce, "turnOff(" in bounce) }
        val off = sourceOf("WirelessDebuggingRequest", "turnOff")
        assertTrue(off, "endsServer = { true }" in off)
    }

    @Test
    fun `the repair on Home is a start with USB, which asks the user for the switch`() {
        val repair = sourceOf("StartActions", "openAdbPortAndStart")
        assertTrue(
            repair,
            "ShizukuReceiverStarter.start(" in repair && "startMethod = ShizukuSettings.StartMethod.USB" in repair,
        )
        assertFalse(repair, "AdbStarter" in repair)
    }
}
