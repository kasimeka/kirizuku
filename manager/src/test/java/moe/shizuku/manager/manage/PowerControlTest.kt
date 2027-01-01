package moe.shizuku.manager.manage

import moe.shizuku.manager.utils.PhoneFolder
import moe.shizuku.manager.utils.Shell
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerControlTest {
    @Test
    fun `the charge starts below where it stops at every step`() {
        listOf(null, 50, 80, 95).forEach { percent ->
            var start = 95
            var stop = 100
            PowerControl.chargeSteps(percent).forEach { step ->
                if (step.end == STOP) stop = step.percent else start = step.percent
                assertTrue("$percent: $start to $stop", start < stop)
            }
            assertEquals(percent ?: 100, stop)
        }
    }

    @Test
    fun `a cluster is read with or without its steps`() {
        val line = "policy4|4 5 6 7|walt|walt performance|2400000|700000 1200000 2400000|700000|2400000"
        assertEquals(
            CpuCluster(
                4,
                4..7,
                "walt",
                listOf("walt", "performance"),
                2_400_000,
                listOf(700_000, 1_200_000, 2_400_000),
            ),
            PowerControl.clusterOf(line),
        )
        assertEquals(
            listOf(700_000, 2_400_000),
            PowerControl.clusterOf("policy0|0|schedutil|schedutil|2400000||700000|2400000")?.frequenciesKhz,
        )
        assertNull(PowerControl.clusterOf("policy0|0 1|||"))
        assertNull(PowerControl.clusterOf("policy*||||||||"))
    }

    private val phone = PhoneFolder().apply { file(BOOT_ID).writeText("a-b\n") }

    @After fun tearDown() = phone.close()

    /** A phone whose heat protection holds the clock at [khz] or lower. */
    private class Hot(private val phone: PhoneFolder, private val khz: Int) : Shell by phone {
        override fun output(command: String): String? {
            val printed = phone.output(command)
            return if (command == "cat $CLOCK") printed?.let { minOf(it.toInt(), khz).toString() } else printed
        }
    }

    private val cluster =
        CpuCluster(0, 0..3, "walt", listOf("walt", "performance"), 1_800_000, listOf(700_000, 2_400_000))

    private fun withCluster() {
        phone.file("/data/adb/x")
        phone.file(CLOCK).writeText("2400000")
        phone.file(GOVERNOR).writeText("walt")
    }

    private fun read(path: String) = phone.file(path).readText().trim()

    @Test
    fun `a clock that was limited while the phone was hot is free again after it`() {
        withCluster()
        assertTrue(PowerControl.setCluster(cluster, maxKhz = 700_000, governor = "performance", phone))
        assertEquals(listOf("700000", "performance"), listOf(CLOCK, GOVERNOR).map(::read))
        assertTrue(PowerControl.resetCpu(Hot(phone, khz = 1_800_000)))
        assertEquals(listOf("2400000", "walt"), listOf(CLOCK, GOVERNOR).map(::read))
        assertFalse(phone.file("/data/adb/kirizuku.cpu").exists())
    }

    @Test
    fun `a second change does not pass for how the phone came`() {
        withCluster()
        assertTrue(PowerControl.setCluster(cluster, maxKhz = null, governor = "performance", phone))
        val changed = cluster.copy(governor = "performance")
        assertTrue(PowerControl.setCluster(changed, maxKhz = 700_000, governor = "performance", phone))
        assertTrue(PowerControl.resetCpu(phone))
        assertEquals(listOf("2400000", "walt"), listOf(CLOCK, GOVERNOR).map(::read))
    }

    @Test
    fun `what an earlier boot wrote down is not put back`() {
        withCluster()
        assertTrue(PowerControl.setCluster(cluster, maxKhz = null, governor = "performance", phone))
        phone.file(BOOT_ID).writeText("c-d\n")
        assertTrue(PowerControl.restore(phone))
        assertEquals("performance", read(GOVERNOR))
    }

    @Test
    fun `a change that names nothing changes nothing`() {
        withCluster()
        assertTrue(PowerControl.setCluster(cluster, maxKhz = null, governor = null, phone))
        assertEquals(listOf("2400000", "walt"), listOf(CLOCK, GOVERNOR).map(::read))
    }

    @Test
    fun `the limit that the phone had comes back`() {
        phone.file("/data/adb/x")
        phone.file(CHARGE_START).writeText("75")
        phone.file(CHARGE_STOP).writeText("80")
        assertTrue(PowerControl.restore(phone))
        assertTrue(PowerControl.setChargeLimit(60, phone))
        assertTrue(PowerControl.setChargeLimit(null, phone))
        assertEquals(listOf("0", "100"), listOf(CHARGE_START, CHARGE_STOP).map(::read))
        assertTrue(PowerControl.restore(phone))
        assertEquals(listOf("75", "80"), listOf(CHARGE_START, CHARGE_STOP).map(::read))
    }

    @Test
    fun `only files of this kind are put back`() {
        assertEquals(mapOf(GOVERNOR to "walt"), PowerControl.originalsOf("a-b\na-b\n$GOVERNOR:walt\n/etc/passwd:x"))
        assertEquals(emptyMap<String, String>(), PowerControl.originalsOf("a-b\nc-d\n$GOVERNOR:walt"))
    }

    private companion object {
        const val BOOT_ID = "/proc/sys/kernel/random/boot_id"
        const val CLOCK = "/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq"
        const val GOVERNOR = "/sys/devices/system/cpu/cpufreq/policy0/scaling_governor"
        const val CHARGE_START = "/sys/class/power_supply/battery/charge_control_start_threshold"
        const val CHARGE_STOP = "/sys/class/power_supply/battery/charge_control_end_threshold"
    }
}
