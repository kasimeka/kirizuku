package moe.shizuku.manager.start

import moe.shizuku.manager.start.StartConfigPolicy.Config
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.start.StartConfigPolicy.TransportMethod
import moe.shizuku.manager.start.StartConfigPolicy.UsbAfterStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostStartTogglesTest {

    private fun baseInput(
        config: Config =
            Config(
                method = TransportMethod.WIRELESS,
                tcpMode = false,
                autoDisableUsb = true,
                autoDisableUsbAfterStart = true,
            ),
        environment: AdbEnvironment =
            AdbEnvironment(
                usbDebugging = false,
                wirelessDebugging = true,
                tcpPort = AdbEnvironment.TcpPort.Unset,
                server = ServerKind.ADB,
            ),
        userUnlocked: Boolean = true,
        developerOptionsPreference: DeveloperOptionsPreference = DeveloperOptionsPreference.UNSET,
        hideDeveloperOptionsAfterStart: Boolean = true,
    ) =
        PostStartInput(
            config = config,
            environment = environment,
            userUnlocked = userUnlocked,
            developerOptionsPreference = developerOptionsPreference,
            hideDeveloperOptionsAfterStart = hideDeveloperOptionsAfterStart,
        )

    @Test
    fun `first start auto-enables and hides Developer options by default`() {
        val plan = planPostStartToggles(baseInput())
        assertTrue(plan.autoEnableDeveloperOptionsHiding)
        assertTrue(plan.hideDeveloperOptions)
    }

    @Test
    fun `a start with root leaves Developer options as they are`() {
        val withRoot =
            planPostStartToggles(
                baseInput(
                    config = Config(method = TransportMethod.ROOT, tcpMode = false),
                    environment =
                        AdbEnvironment(
                            usbDebugging = true,
                            wirelessDebugging = false,
                            tcpPort = AdbEnvironment.TcpPort.Unset,
                            server = ServerKind.ROOT,
                        ),
                )
            )
        assertFalse(withRoot.autoEnableDeveloperOptionsHiding)
        assertFalse(withRoot.hideDeveloperOptions)
    }

    @Test
    fun `explicitly enabled Developer options hiding does not re-enable preference`() {
        val plan =
            planPostStartToggles(
                baseInput(
                    developerOptionsPreference = DeveloperOptionsPreference.ENABLED,
                    hideDeveloperOptionsAfterStart = true,
                )
            )
        assertFalse(plan.autoEnableDeveloperOptionsHiding)
        assertTrue(plan.hideDeveloperOptions)
    }

    @Test
    fun `explicitly disabled Developer options hiding stays off`() {
        val plan = planPostStartToggles(baseInput(developerOptionsPreference = DeveloperOptionsPreference.DISABLED))
        assertFalse(plan.autoEnableDeveloperOptionsHiding)
        assertFalse(plan.hideDeveloperOptions)
    }

    /** Root is the method in Settings, and was refused: the server came over Wireless debugging instead. */
    @Test
    fun `the last switch that keeps the server up stays on, whatever the method`() {
        fun disablesWireless(usbIsOn: Boolean, turnsUsbOff: Boolean) =
            planPostStartToggles(
                    baseInput(
                        config =
                            Config(
                                method = TransportMethod.ROOT,
                                tcpMode = false,
                                autoDisableUsb = turnsUsbOff,
                                autoDisableUsbAfterStart = turnsUsbOff,
                                autoDisableWireless = true,
                                autoDisableWirelessAfterStart = true,
                            ),
                        environment = baseInput().environment.copy(usbDebugging = usbIsOn),
                    )
                )
                .disableWireless
        assertFalse(disablesWireless(usbIsOn = false, turnsUsbOff = false))
        assertFalse("not both", disablesWireless(usbIsOn = true, turnsUsbOff = true))
        assertTrue(disablesWireless(usbIsOn = true, turnsUsbOff = false))
    }

    @Test
    fun `wireless with TCP mode honours auto-disable wireless and blocks USB auto-disable`() {
        val plan =
            planPostStartToggles(
                baseInput(
                    config =
                        Config(
                            method = TransportMethod.WIRELESS,
                            tcpMode = true,
                            autoDisableUsb = true,
                            autoDisableUsbAfterStart = true,
                            autoDisableWireless = true,
                            autoDisableWirelessAfterStart = true,
                        ),
                    environment =
                        AdbEnvironment(
                            usbDebugging = true,
                            wirelessDebugging = true,
                            tcpPort = AdbEnvironment.TcpPort.Unset,
                            server = ServerKind.ADB,
                        ),
                    developerOptionsPreference = DeveloperOptionsPreference.DISABLED,
                )
            )
        assertEquals(UsbAfterStart.LEAVE, plan.usbAction)
        assertTrue(plan.disableWireless)
    }

    /** Android 17 hides the switches from the app, and only the server says that one is off. */
    @Test
    fun hidingDeveloperOptionsTurnsNoSwitchOnThatIsOff() {
        val needed = StartConfigPolicy.RequiredTransports(keepUsb = true, keepWireless = true)
        val onlyWireless = baseInput().environment
        assertEquals(needed.copy(keepUsb = false), needed.thatAreOn(onlyWireless))
        assertEquals(needed, needed.thatAreOn(onlyWireless.copy(usbDebugging = true)))
        val onlyUsb = onlyWireless.copy(usbDebugging = true, wirelessDebugging = false)
        assertEquals(needed.copy(keepWireless = false), needed.thatAreOn(onlyUsb))
    }
}
