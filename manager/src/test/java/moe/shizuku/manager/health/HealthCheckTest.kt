package moe.shizuku.manager.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthCheckTest {

    private fun healthySnapshot(miui: Boolean = false) =
        HealthSnapshot(
            notificationsAllowed = true,
            localNetwork = OptionalPermissionState.NotRequired,
            hotspot = OptionalPermissionState.NotRequired,
            writeSecureSettings = true,
            batteryUnrestricted = true,
            backgroundRestricted = false,
            exactAlarms = ExactAlarmState.Allowed,
            usageAccess = true,
            dump = true,
            accessibility = true,
            miui = miui,
        )

    @Test
    fun `healthy rows omit remedial actions and omit unrequired optional permissions`() {
        val byId = evaluateHealth(healthySnapshot()).associateBy { it.id }

        assertNull(byId.getValue(HealthCheckId.NOTIFICATIONS).action)
        assertNull(byId.getValue(HealthCheckId.WRITE_SECURE_SETTINGS).action)
        assertNull(byId.getValue(HealthCheckId.BATTERY_OPTIMIZATION).action)
        assertNull(byId.getValue(HealthCheckId.BACKGROUND_RESTRICTION).action)
        assertNull(byId.getValue(HealthCheckId.EXACT_ALARMS).action)
        assertNull(byId.getValue(HealthCheckId.USAGE_ACCESS).action)
        assertNull(byId.getValue(HealthCheckId.DUMP).action)
        assertNull(byId.getValue(HealthCheckId.ACCESSIBILITY).action)
        assertFalse(HealthCheckId.LOCAL_NETWORK in byId)
        assertFalse(HealthCheckId.HOTSPOT in byId)
    }

    @Test
    fun `missing required items need attention with direct repair actions`() {
        val byId =
            evaluateHealth(
                    healthySnapshot().copy(
                        notificationsAllowed = false,
                        localNetwork = OptionalPermissionState.Missing,
                        hotspot = OptionalPermissionState.Missing,
                        writeSecureSettings = false,
                        batteryUnrestricted = false,
                        backgroundRestricted = true,
                        exactAlarms = ExactAlarmState.Missing,
                    )
                )
                .associateBy { it.id }

        assertEquals(HealthStatus.NEEDS_ATTENTION, byId.getValue(HealthCheckId.NOTIFICATIONS).status)
        assertEquals(HealthAction.OpenNotifications, byId.getValue(HealthCheckId.NOTIFICATIONS).action)
        assertEquals(HealthAction.RequestLocalNetwork, byId.getValue(HealthCheckId.LOCAL_NETWORK).action)
        assertEquals(HealthAction.RequestHotspot, byId.getValue(HealthCheckId.HOTSPOT).action)
        assertEquals(HealthAction.CopyWriteSecureCommand, byId.getValue(HealthCheckId.WRITE_SECURE_SETTINGS).action)
        assertEquals(HealthAction.FixBattery, byId.getValue(HealthCheckId.BATTERY_OPTIMIZATION).action)
        assertEquals(HealthAction.OpenAppInfo, byId.getValue(HealthCheckId.BACKGROUND_RESTRICTION).action)
        assertEquals(HealthAction.OpenExactAlarms, byId.getValue(HealthCheckId.EXACT_ALARMS).action)
    }

    @Test
    fun `ungranted optional features are marked optional rather than needs attention`() {
        val byId =
            evaluateHealth(
                    healthySnapshot().copy(
                        usageAccess = false,
                        dump = false,
                        accessibility = false,
                    )
                )
                .associateBy { it.id }

        assertEquals(HealthStatus.OPTIONAL, byId.getValue(HealthCheckId.USAGE_ACCESS).status)
        assertEquals(HealthAction.GrantUsageAccess, byId.getValue(HealthCheckId.USAGE_ACCESS).action)
        assertEquals(HealthStatus.OPTIONAL, byId.getValue(HealthCheckId.DUMP).status)
        assertEquals(HealthAction.GrantDump, byId.getValue(HealthCheckId.DUMP).action)
        assertEquals(HealthStatus.OPTIONAL, byId.getValue(HealthCheckId.ACCESSIBILITY).status)
        assertEquals(HealthAction.OpenAccessibility, byId.getValue(HealthCheckId.ACCESSIBILITY).action)
    }

    @Test
    fun `vendor specific items sit at the bottom and miui row appears only on miui`() {
        val nonMiui = evaluateHealth(healthySnapshot(miui = false)).map { it.id }
        val miui = evaluateHealth(healthySnapshot(miui = true)).map { it.id }

        assertFalse(HealthCheckId.MIUI_MOBILE_DATA in nonMiui)
        assertEquals(HealthCheckId.AUTOSTART, nonMiui.last())
        assertTrue(HealthCheckId.MIUI_MOBILE_DATA in miui)
        assertEquals(listOf(HealthCheckId.AUTOSTART, HealthCheckId.MIUI_MOBILE_DATA), miui.takeLast(2))
    }
}
