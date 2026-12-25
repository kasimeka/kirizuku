package moe.shizuku.manager.toolbox.powerthermal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** core.test.ts from the power-thermal module, case for case, plus what the port added. */
class TelemetryTest {

    private val throttled =
        """
        uid=2000
        low_power=0
        perf_mode=1
        speed_mode=0
        fixed_perf=false
        thermal_status=0
        sconfig=30
        board_temp_mc=43377
        usb_online=1
        battery_level=73
        battery_temp_dc=409
        ac_powered=true
        usb_powered=false
        cpu.0=1804800:1804800:1804800:walt
        cpu.1=1804800:1804800:1804800:walt
        cpu.4=1324800:1324800:2496000:walt
        cpu.5=1324800:1324800:2496000:walt
        cpu.7=787200:1286400:2918400:walt
        """
            .trimIndent()

    @Test
    fun `parses Xiaomi mi_thermald frequency cap while Android Thermal Status is 0`() {
        val t = parseTelemetry(throttled)

        assertEquals(2000, t.uid)
        assertFalse(t.canWriteSysfs)
        assertEquals(PowerMode.PERFORMANCE, t.activeMode)
        assertEquals(43.4, requireNotNull(t.boardTempC), 0.0)
        assertEquals(40.9, requireNotNull(t.batteryTempC), 0.0)
        assertEquals(73, t.batteryLevel)
        assertTrue(t.charging)
        assertEquals(30, t.sconfig)

        assertEquals(3, t.clusters.size)
        assertEquals(ClusterLabel.Little, t.clusters[0].label)
        assertEquals(100, t.clusters[0].capPercent)
        assertEquals(ClusterLabel.Big, t.clusters[1].label)
        assertEquals(53, t.clusters[1].capPercent)
        assertEquals(ClusterLabel.Prime, t.clusters[2].label)
        assertEquals(44, t.clusters[2].capPercent)

        assertEquals(ThrottleVerdict.MiThermald(worstCapPercent = 44, sconfig = 30), t.throttle)
    }

    @Test
    fun `reports no throttling when all clusters are at hardware max`() {
        val t =
            parseTelemetry(
                """
                uid=0
                low_power=0
                perf_mode=0
                speed_mode=0
                fixed_perf=false
                thermal_status=0
                sconfig=0
                cpu.0=1804800:1804800:1804800:walt
                cpu.4=2496000:2496000:2496000:walt
                cpu.7=2918400:2918400:2918400:walt
                """
                    .trimIndent()
            )
        assertTrue(t.canWriteSysfs)
        assertEquals(PowerMode.BALANCED, t.activeMode)
        assertEquals(ThrottleVerdict.None, t.throttle)
    }

    @Test
    fun `detects Android HAL throttling when thermal_status is above 0`() {
        assertEquals(
            ThrottleVerdict.AndroidHal(thermalStatus = 2, worstCapPercent = null),
            detectThrottling(emptyList(), thermalStatus = 2, sconfig = 10),
        )
    }

    @Test
    fun `resolves active mode precedence cleanly`() {
        assertEquals(PowerMode.FIXED, resolveActiveMode(lowPower = false, perfMode = false, fixedPerf = true))
        assertEquals(PowerMode.SAVER, resolveActiveMode(lowPower = true, perfMode = true, fixedPerf = false))
        assertEquals(PowerMode.PERFORMANCE, resolveActiveMode(lowPower = false, perfMode = true, fixedPerf = false))
        assertEquals(PowerMode.BALANCED, resolveActiveMode(lowPower = false, perfMode = false, fixedPerf = false))
    }

    @Test
    fun `formats kHz as GHz`() {
        assertEquals("2.92 GHz", formatGhz(2_918_400))
        assertEquals("—", formatGhz(null))
    }

    @Test
    fun `cluster names follow how many clusters there are`() {
        fun labels(vararg hw: Long) =
            groupClusters(hw.mapIndexed { i, khz -> CpuCore(i, khz, khz, khz, null) }).map { it.label }
        assertEquals(listOf(ClusterLabel.Whole), labels(1))
        assertEquals(listOf(ClusterLabel.Little, ClusterLabel.Big), labels(1, 2))
        assertEquals((0 until 4).map { ClusterLabel.Numbered(it) }, labels(4, 3, 2, 1))
    }

    @Test
    fun `cores without a hardware maximum are left out, and a cluster reads its fastest and its tightest cap`() {
        val clusters =
            groupClusters(
                listOf(
                    CpuCore(3, curKhz = 500, maxKhz = 900, hwMaxKhz = 1000, governor = null),
                    CpuCore(1, curKhz = 700, maxKhz = 800, hwMaxKhz = 1000, governor = "walt"),
                    CpuCore(2, curKhz = 900, maxKhz = 900, hwMaxKhz = null, governor = null),
                    CpuCore(4, curKhz = 900, maxKhz = 900, hwMaxKhz = 0, governor = null),
                )
            )
        assertEquals(listOf(CpuCluster(ClusterLabel.Whole, listOf(1, 3), 700, 800, 1000, 80, "walt")), clusters)
    }

    @Test
    fun `a cap above the hardware maximum still reads 100 percent`() {
        assertEquals(100, groupClusters(listOf(CpuCore(0, 1, 1200, 1000, null))).single().capPercent)
    }

    @Test
    fun `missing or garbled values are unknown, and charging is any of three sources`() {
        val t = parseTelemetry("uid=\nbattery_level=abc\nusb_online=1\ncpu.x=1:2:3:g\n=junk\nnonsense")
        assertEquals(null, t.uid)
        assertEquals(null, t.batteryLevel)
        assertTrue(t.charging)
        assertTrue(t.clusters.isEmpty())
        assertFalse(parseTelemetry("ac_powered=false\nusb_powered=0").charging)
    }

    @Test
    fun `a cpu line is what power sh prints`() {
        assertEquals("cpu.4=1:2:3:walt", cpuLine(4, "1", "2", "3", "walt"))
        assertEquals("cpu.0=:::", cpuLine(0, null, null, null, null))
        assertEquals(
            listOf(CpuCore(2, 1, 2, 3, "walt")),
            parseCores(cpuLine(2, "1", "2", "3", "walt") + "\n" + cpuLine(3, null, null, null, null)).take(1),
        )
    }

    @Test
    fun `each mode is the commands power sh's apply_mode runs, in its order`() {
        assertEquals(
            listOf(
                "cmd power set-fixed-performance-mode-enabled false",
                "cmd power set-mode 1",
                "settings put system POWER_PERFORMANCE_MODE_OPEN 0",
                "settings put system speed_mode 0",
                "settings put secure speed_mode_enable 0",
            ),
            PowerMode.SAVER.commands,
        )
        assertEquals(
            listOf(
                "cmd power set-fixed-performance-mode-enabled false",
                "cmd power set-mode 0",
                "settings put system POWER_PERFORMANCE_MODE_OPEN 0",
                "settings put system speed_mode 0",
                "settings put secure speed_mode_enable 0",
            ),
            PowerMode.BALANCED.commands,
        )
        assertEquals(
            listOf(
                "cmd power set-mode 0",
                "cmd power set-fixed-performance-mode-enabled false",
                "settings put system POWER_PERFORMANCE_MODE_OPEN 1",
                "settings put system speed_mode 1",
                "settings put secure speed_mode_enable 1",
            ),
            PowerMode.PERFORMANCE.commands,
        )
        assertEquals(
            listOf(
                "cmd power set-mode 0",
                "cmd power set-fixed-performance-mode-enabled true",
                "settings put system POWER_PERFORMANCE_MODE_OPEN 1",
                "settings put system speed_mode 1",
                "settings put secure speed_mode_enable 1",
            ),
            PowerMode.FIXED.commands,
        )
    }

    @Test
    fun `sconfig is a plain non-negative number`() {
        assertEquals(30, parseSconfig(" 30 "))
        assertEquals(0, parseSconfig("0"))
        listOf("", "-1", "+3", "3.0", "abc", "9999999999").forEach { assertEquals(it, null, parseSconfig(it)) }
        assertEquals("printf '%s' 30 > /sys/class/thermal/thermal_message/sconfig", sconfigWriteCommand(30))
    }

    @Test
    fun `the status script leaves the cpu loop out when the app read cpufreq itself`() {
        assertTrue("cpufreq" in statusScript(withCpu = true))
        assertFalse("cpufreq" in statusScript(withCpu = false))
        assertTrue("thermal_message/sconfig" in statusScript(withCpu = false))
    }
}
