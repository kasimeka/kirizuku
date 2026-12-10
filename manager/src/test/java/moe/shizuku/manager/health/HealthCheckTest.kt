package moe.shizuku.manager.health

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthCheckTest {

    private fun healthySnapshot(
        method: ShizukuSettings.StartMethod = ShizukuSettings.StartMethod.LOOPBACK,
        miui: Boolean = false,
    ) =
        HealthSnapshot(
            running = true,
            method = method,
            developerOptions = DeveloperOptionsState.On,
            usbDebugging = DebugSwitchState.OFF,
            wirelessDebugging = DebugSwitchState.ON,
            writeSecureSettings = true,
            batteryUnrestricted = true,
            backgroundRestricted = false,
            notificationsAllowed = true,
            exactAlarms = ExactAlarmState.Allowed,
            localNetwork = LocalNetworkState.NotRequired,
            miui = miui,
        )

    @Test
    fun `a switch that is on is ok`() {
        assertEquals(HealthStatus.OK, healthStatusForSwitch(DebugSwitchState.ON, required = true))
        assertEquals(HealthStatus.OK, healthStatusForSwitch(DebugSwitchState.ON, required = false))
    }

    @Test
    fun `a required switch that is off needs attention`() {
        assertEquals(
            HealthStatus.NEEDS_ATTENTION,
            healthStatusForSwitch(DebugSwitchState.OFF, required = true),
        )
    }

    @Test
    fun `an unrequired or intentionally off switch is ok`() {
        assertEquals(HealthStatus.OK, healthStatusForSwitch(DebugSwitchState.OFF, required = false))
        assertEquals(
            HealthStatus.OK,
            healthStatusForSwitch(DebugSwitchState.OFF, required = true, intentionallyOff = true),
        )
    }

    @Test
    fun `a switch Android hides is unknown, never guessed`() {
        assertEquals(HealthStatus.UNKNOWN, healthStatusForSwitch(DebugSwitchState.UNKNOWN, required = true))
        assertEquals(HealthStatus.UNKNOWN, healthStatusForSwitch(DebugSwitchState.UNKNOWN, required = false))
    }

    @Test
    fun `wireless and loopback require wireless debugging and not usb debugging`() {
        for (method in listOf(ShizukuSettings.StartMethod.WIRELESS, ShizukuSettings.StartMethod.LOOPBACK)) {
            val byId =
                evaluateHealth(
                        healthySnapshot(method = method)
                            .copy(wirelessDebugging = DebugSwitchState.OFF, usbDebugging = DebugSwitchState.OFF)
                    )
                    .associateBy { it.id }

            assertEquals(HealthStatus.NEEDS_ATTENTION, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).status)
            assertEquals(HealthDetail.WIRELESS_OFF_REQUIRED, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).detail)
            assertEquals(HealthAction.OpenWirelessDebugging, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).action)
            assertEquals(HealthStatus.OK, byId.getValue(HealthCheckId.USB_DEBUGGING).status)
            assertEquals(HealthDetail.USB_OFF_NOT_REQUIRED, byId.getValue(HealthCheckId.USB_DEBUGGING).detail)
            assertNull(byId.getValue(HealthCheckId.USB_DEBUGGING).action)
        }
    }

    @Test
    fun `usb start method requires usb debugging and not wireless debugging`() {
        val byId =
            evaluateHealth(
                    healthySnapshot(method = ShizukuSettings.StartMethod.USB)
                        .copy(wirelessDebugging = DebugSwitchState.OFF, usbDebugging = DebugSwitchState.OFF)
                )
                .associateBy { it.id }

        assertEquals(HealthStatus.OK, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).status)
        assertNull(byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).action)
        assertEquals(HealthStatus.NEEDS_ATTENTION, byId.getValue(HealthCheckId.USB_DEBUGGING).status)
        assertEquals(HealthDetail.USB_OFF_REQUIRED, byId.getValue(HealthCheckId.USB_DEBUGGING).detail)
        assertEquals(HealthAction.OpenDeveloperOptions, byId.getValue(HealthCheckId.USB_DEBUGGING).action)
    }

    @Test
    fun `developer options states map cleanly without contradictory combinations`() {
        assertEquals(
            DeveloperOptionsState.On,
            developerOptionsStateOf(DebugSwitchState.ON, intentionallyOff = true),
        )
        assertEquals(
            DeveloperOptionsState.IntentionallyOff,
            developerOptionsStateOf(DebugSwitchState.OFF, intentionallyOff = true),
        )
        assertEquals(
            DeveloperOptionsState.Off,
            developerOptionsStateOf(DebugSwitchState.OFF, intentionallyOff = false),
        )
        assertEquals(
            DeveloperOptionsState.Unknown,
            developerOptionsStateOf(DebugSwitchState.UNKNOWN, intentionallyOff = true),
        )

        val intentional =
            evaluateHealth(healthySnapshot().copy(developerOptions = DeveloperOptionsState.IntentionallyOff))
                .first { it.id == HealthCheckId.DEVELOPER_OPTIONS }
        assertEquals(HealthStatus.OK, intentional.status)
        assertEquals(HealthDetail.DEVELOPER_INTENTIONALLY_OFF, intentional.detail)
        assertNull(intentional.action)

        val unknown =
            evaluateHealth(healthySnapshot().copy(developerOptions = DeveloperOptionsState.Unknown))
                .first { it.id == HealthCheckId.DEVELOPER_OPTIONS }
        assertEquals(HealthStatus.UNKNOWN, unknown.status)
        assertEquals(HealthAction.OpenDeveloperOptions, unknown.action)
    }

    @Test
    fun `healthy rows omit remedial actions while degraded rows attach them`() {
        val okById = evaluateHealth(healthySnapshot()).associateBy { it.id }
        assertNull(okById.getValue(HealthCheckId.WRITE_SECURE_SETTINGS).action)
        assertNull(okById.getValue(HealthCheckId.BATTERY_OPTIMIZATION).action)
        assertNull(okById.getValue(HealthCheckId.BACKGROUND_RESTRICTION).action)
        assertNull(okById.getValue(HealthCheckId.NOTIFICATIONS).action)
        assertNull(okById.getValue(HealthCheckId.EXACT_ALARMS).action)
        assertFalse(HealthCheckId.LOCAL_NETWORK in okById)

        val degradedById =
            evaluateHealth(
                    healthySnapshot().copy(
                        running = false,
                        writeSecureSettings = false,
                        batteryUnrestricted = false,
                        backgroundRestricted = true,
                        notificationsAllowed = false,
                        exactAlarms = ExactAlarmState.Missing,
                        localNetwork = LocalNetworkState.Missing,
                    )
                )
                .associateBy { it.id }
        assertEquals(HealthStatus.NEEDS_ATTENTION, degradedById.getValue(HealthCheckId.SERVICE).status)
        assertEquals(HealthAction.OpenPermissions, degradedById.getValue(HealthCheckId.WRITE_SECURE_SETTINGS).action)
        assertEquals(HealthAction.FixBattery, degradedById.getValue(HealthCheckId.BATTERY_OPTIMIZATION).action)
        assertEquals(HealthAction.OpenAppInfo, degradedById.getValue(HealthCheckId.BACKGROUND_RESTRICTION).action)
        assertEquals(HealthAction.OpenNotifications, degradedById.getValue(HealthCheckId.NOTIFICATIONS).action)
        assertEquals(HealthAction.OpenExactAlarms, degradedById.getValue(HealthCheckId.EXACT_ALARMS).action)
        assertEquals(HealthAction.RequestLocalNetwork, degradedById.getValue(HealthCheckId.LOCAL_NETWORK).action)
    }

    @Test
    fun `local network granted row has ok status and no action`() {
        val entry =
            evaluateHealth(healthySnapshot().copy(localNetwork = LocalNetworkState.Granted))
                .first { it.id == HealthCheckId.LOCAL_NETWORK }
        assertEquals(HealthStatus.OK, entry.status)
        assertNull(entry.action)
    }

    @Test
    fun `miui mobile data row appears only on miui`() {
        val nonMiui = evaluateHealth(healthySnapshot(miui = false)).map { it.id }
        val miui = evaluateHealth(healthySnapshot(miui = true)).map { it.id }

        assertFalse(HealthCheckId.MIUI_MOBILE_DATA in nonMiui)
        assertTrue(HealthCheckId.MIUI_MOBILE_DATA in miui)
    }
}
