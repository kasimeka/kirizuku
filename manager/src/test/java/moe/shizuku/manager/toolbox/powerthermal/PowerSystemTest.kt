package moe.shizuku.manager.toolbox.powerthermal

import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerSystemTest {

    private fun telemetry(text: String) = parseTelemetry(text)

    @Test
    fun `a mode runs its commands in order, one each`() {
        val shell = RecordingShell(failing = setOf("cmd power set-fixed-performance-mode-enabled true"))
        PowerSystem.applyMode(shell, PowerMode.FIXED)
        assertEquals(PowerMode.FIXED.commands, shell.commands)
    }

    @Test
    fun `a mode is applied only when the flags read back as it`() {
        assertEquals(ModeOutcome.Applied, modeOutcome(PowerMode.FIXED, telemetry("fixed_perf=true")))
        assertEquals(
            ModeOutcome.NotConfirmed(PowerMode.PERFORMANCE),
            modeOutcome(PowerMode.FIXED, telemetry("fixed_perf=false\nperf_mode=1")),
        )
        assertEquals(ModeOutcome.Unreadable, modeOutcome(PowerMode.SAVER, null))
    }

    @Test
    fun `sconfig is applied only when it reads back`() {
        assertEquals(SconfigOutcome.Applied, sconfigOutcome(30, written = true, telemetry("sconfig=30")))
        assertEquals(SconfigOutcome.NotConfirmed(0), sconfigOutcome(30, written = true, telemetry("sconfig=0")))
        assertEquals(SconfigOutcome.NotConfirmed(null), sconfigOutcome(30, written = true, null))
        assertEquals(SconfigOutcome.WriteFailed, sconfigOutcome(30, written = false, telemetry("sconfig=30")))
    }

    @Test
    fun `the app's own cpufreq reads join the shell's, which then skips them`() {
        val shell = RecordingShell { "uid=2000" }
        val read = PowerSystem.read(shell, cpuLines = "cpu.0=1:2:2:walt")
        assertEquals(statusScript(withCpu = false), shell.commands.single())
        assertEquals(1, read?.clusters?.size)
    }

    @Test
    fun `without them the shell reads cpufreq, and no answer is no telemetry`() {
        val shell = RecordingShell()
        assertNull(PowerSystem.read(shell, cpuLines = null))
        assertEquals(statusScript(withCpu = true), shell.commands.single())
    }
}
