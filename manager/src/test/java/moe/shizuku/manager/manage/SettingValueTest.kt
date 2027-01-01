package moe.shizuku.manager.manage

import moe.shizuku.manager.start.SettingTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingValueTest {

    private val services = ReadBack.COMPONENT_LIST

    @Test
    fun `the accessibility service list is read back as components`() {
        val key = Signal.ACCESSIBILITY.keys.single { it.name == "enabled_accessibility_services" }
        assertEquals(ReadBack.COMPONENT_LIST, key.readBack)
    }

    @Test
    fun `accessibility services kept in another order or with short class names are the same list`() {
        assertTrue(
            sameSettingValue(
                services,
                read = "com.b/.B:com.a/com.a.A",
                written = "com.a/.A:com.b/com.b.B",
            )
        )
    }

    @Test
    fun `an accessibility service the platform dropped is a different list`() {
        assertFalse(sameSettingValue(services, read = "com.a/.A", written = "com.a/.A:com.b/.B"))
    }

    @Test
    fun `no accessibility services read as unset or empty are the same`() {
        assertTrue(sameSettingValue(services, read = null, written = ""))
    }

    @Test
    fun `any other setting must read back exactly`() {
        assertTrue(sameSettingValue(ReadBack.EXACT, read = "1", written = "1"))
        assertFalse(sameSettingValue(ReadBack.EXACT, read = "1", written = "01"))
        assertFalse(sameSettingValue(ReadBack.EXACT, read = null, written = ""))
    }

    private val exact = SettingKey(SettingTable.GLOBAL, "private_dns_mode", hidden = "off")
    private val list = SettingKey(SettingTable.SECURE, "services", hidden = "", readBack = services)

    @Test
    fun `what was hidden goes back to what it was`() {
        assertEquals("hostname", valueAfterHiding(exact, original = "hostname", current = "off"))
        assertEquals("hostname", valueAfterHiding(exact, original = "hostname", current = null))
        assertEquals(null, valueAfterHiding(exact, original = null, current = "off"))
        assertEquals("com.a/.A", valueAfterHiding(list, original = "com.a/.A", current = ""))
    }

    @Test
    fun `a switch that Android hides from the app goes back to what it was, off too`() {
        val switch = SettingKey(SettingTable.GLOBAL, "adb_enabled", hidden = "0", visible = "1")
        assertEquals("0", redactedAfterHiding(switch, recorded = "0", current = "0"))
        assertEquals("1", redactedAfterHiding(switch, recorded = "1", current = "0"))
        assertEquals("turned on meanwhile", "1", redactedAfterHiding(switch, recorded = "0", current = "1"))
        assertEquals("nobody could say", "1", redactedAfterHiding(switch, recorded = null, current = null))
    }

    @Test
    fun `what somebody chose while it was hidden stays`() =
        assertEquals("opportunistic", valueAfterHiding(exact, original = "hostname", current = "opportunistic"))

    @Test
    fun `an accessibility service turned on while the others were hidden joins them`() =
        assertEquals("com.a/.A:com.b/.B", valueAfterHiding(list, original = "com.a/.A", current = "com.b/.B"))
}
