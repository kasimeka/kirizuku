package moe.shizuku.manager.health

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.DebugSwitchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HealthCheckTest {

    private fun healthySnapshot(
        method: ShizukuSettings.StartMethod = ShizukuSettings.StartMethod.LOOPBACK,
        miui: Boolean = false,
    ) =
        HealthSnapshot(
            running = true,
            method = method,
            developerOptions = DebugSwitchState.ON,
            developerOptionsIntentionallyOff = false,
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
    fun `loopback requires wireless debugging and not usb debugging`() {
        val byId =
            evaluateHealth(
                    healthySnapshot(method = ShizukuSettings.StartMethod.LOOPBACK)
                        .copy(wirelessDebugging = DebugSwitchState.OFF, usbDebugging = DebugSwitchState.OFF)
                )
                .associateBy { it.id }

        assertEquals(HealthStatus.NEEDS_ATTENTION, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).status)
        assertEquals(HealthDetail.WIRELESS_OFF_REQUIRED, byId.getValue(HealthCheckId.WIRELESS_DEBUGGING).detail)
        assertEquals(HealthStatus.OK, byId.getValue(HealthCheckId.USB_DEBUGGING).status)
        assertEquals(HealthDetail.USB_OFF_NOT_REQUIRED, byId.getValue(HealthCheckId.USB_DEBUGGING).detail)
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
        assertEquals(HealthStatus.NEEDS_ATTENTION, byId.getValue(HealthCheckId.USB_DEBUGGING).status)
        assertEquals(HealthDetail.USB_OFF_REQUIRED, byId.getValue(HealthCheckId.USB_DEBUGGING).detail)
    }

    @Test
    fun `developer options intentionally off stays ok`() {
        val entry =
            evaluateHealth(
                    healthySnapshot().copy(
                        developerOptions = DebugSwitchState.OFF,
                        developerOptionsIntentionallyOff = true,
                    )
                )
                .first { it.id == HealthCheckId.DEVELOPER_OPTIONS }

        assertEquals(HealthStatus.OK, entry.status)
        assertEquals(HealthDetail.DEVELOPER_INTENTIONALLY_OFF, entry.detail)
    }

    @Test
    fun `miui mobile data row appears only on miui`() {
        val nonMiui = evaluateHealth(healthySnapshot(miui = false)).map { it.id }
        val miui = evaluateHealth(healthySnapshot(miui = true)).map { it.id }

        assertEquals(false, HealthCheckId.MIUI_MOBILE_DATA in nonMiui)
        assertEquals(true, HealthCheckId.MIUI_MOBILE_DATA in miui)
    }

    @Test
    fun `exact alarms and local network omit unnecessary rows or actions`() {
        val byId =
            evaluateHealth(
                    healthySnapshot().copy(
                        exactAlarms = ExactAlarmState.NotRequired,
                        localNetwork = LocalNetworkState.Missing("android.permission.NEARBY_WIFI_DEVICES"),
                    )
                )
                .associateBy { it.id }

        assertNull(byId.getValue(HealthCheckId.EXACT_ALARMS).action)
        assertEquals(
            HealthAction.RequestPermission("android.permission.NEARBY_WIFI_DEVICES"),
            byId.getValue(HealthCheckId.LOCAL_NETWORK).action,
        )
    }
}
