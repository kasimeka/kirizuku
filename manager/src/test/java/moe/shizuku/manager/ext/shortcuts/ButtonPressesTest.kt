package moe.shizuku.manager.ext.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ButtonPressesTest {
    private fun line(code: String, value: String, at: String = "950.657769") = "[     $at] 0001 $code $value"

    private fun down(button: Button, atMs: Long) = ButtonEvent(button, isDown = true, atMs = atMs)

    private fun up(button: Button, atMs: Long) = ButtonEvent(button, isDown = false, atMs = atMs)

    private fun pressed(vararg events: ButtonEvent): List<ShortcutEvent> {
        var held = HeldButtons()
        return events.mapNotNull { event -> held.after(event).also { held = it.held }.pressed }
    }

    @Test
    fun `reads a button going down and up with its time`() {
        assertEquals(down(Button.VOLUME_DOWN, 950_657), ButtonEvent.parse(line("0072", "00000001")))
        assertEquals(up(Button.POWER, 950_657), ButtonEvent.parse(line("0074", "00000000")))
    }

    @Test
    fun `takes no notice of repeats, other keys and what ends an event`() {
        assertNull(ButtonEvent.parse(line("0072", "00000002")))
        assertNull(ButtonEvent.parse(line("00a0", "00000001")))
        assertNull(ButtonEvent.parse("[     950.657769] 0000 0000 00000000"))
        assertNull(ButtonEvent.parse("could not open /dev/input/event1, Permission denied"))
    }

    @Test
    fun `a pair counts once, in either order`() {
        val once = listOf(ShortcutEvent.POWER_VOLUME_DOWN)
        assertEquals(once, pressed(down(Button.VOLUME_DOWN, 0), down(Button.POWER, 40), up(Button.POWER, 300)))
        assertEquals(once, pressed(down(Button.POWER, 0), down(Button.VOLUME_DOWN, 150), up(Button.POWER, 300)))
    }

    @Test
    fun `the second one late is no pair`() {
        assertEquals(emptyList<ShortcutEvent>(), pressed(down(Button.VOLUME_DOWN, 0), down(Button.POWER, 151)))
        assertEquals(
            emptyList<ShortcutEvent>(),
            pressed(down(Button.VOLUME_DOWN, 0), down(Button.POWER, 200), up(Button.VOLUME_DOWN, 250)),
        )
    }

    @Test
    fun `a button alone counts as it comes up`() {
        assertEquals(emptyList<ShortcutEvent>(), pressed(down(Button.VOLUME_DOWN, 0)))
        assertEquals(
            listOf(ShortcutEvent.VOLUME_DOWN, ShortcutEvent.POWER),
            pressed(
                down(Button.VOLUME_DOWN, 0),
                up(Button.VOLUME_DOWN, 90),
                down(Button.POWER, 100),
                up(Button.POWER, 180),
                up(Button.POWER, 180),
            ),
        )
    }

    @Test
    fun `a button held long is no press`() =
        assertEquals(emptyList<ShortcutEvent>(), pressed(down(Button.POWER, 0), up(Button.POWER, 501)))

    @Test
    fun `power held while volume down is tapped again is no second press`() {
        val events =
            arrayOf(
                down(Button.POWER, 0),
                down(Button.VOLUME_DOWN, 20),
                up(Button.VOLUME_DOWN, 100),
                down(Button.VOLUME_DOWN, 400),
            )
        assertEquals(listOf(ShortcutEvent.POWER_VOLUME_DOWN), pressed(*events))
    }

    @Test
    fun `a press that two devices report counts once`() {
        assertEquals(
            listOf(ShortcutEvent.POWER_VOLUME_DOWN),
            pressed(down(Button.VOLUME_DOWN, 0), down(Button.POWER, 20), down(Button.POWER, 20)),
        )
    }

    @Test
    fun `both volume buttons are a pair of their own`() {
        assertEquals(
            listOf(ShortcutEvent.VOLUME_UP_DOWN),
            pressed(down(Button.VOLUME_UP, 0), down(Button.VOLUME_DOWN, 10)),
        )
    }

    @Test
    fun `listens to the devices with the buttons and never to a touch screen`() {
        val listing =
            """
            add device 1: /dev/input/event4
              name:     "touchpanel"
              events:
                KEY (0001): 0074  008f  014a
                ABS (0003): 002f  : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
            add device 2: /dev/input/event2
              name:     "pmic_pwrkey"
              events:
                KEY (0001): 0074
            add device 3: /dev/input/event1
              name:     "gpio-keys"
              events:
                KEY (0001): 0066  00d9
                            0073
                SW  (0005): 0000
            add device 4: /dev/input/event7
              name:     "headset"
              events:
                KEY (0001): 00a4
            """
                .trimIndent()
        assertEquals(
            listOf("/dev/input/event2", "/dev/input/event1"),
            buttonDevices(listing, ShortcutEvent.entries.toSet()),
        )
        assertEquals(
            listOf("/dev/input/event2", "/dev/input/event1"),
            buttonDevices(listing, setOf(ShortcutEvent.VOLUME_UP)),
        )
        assertEquals(listOf("/dev/input/event1"), buttonDevices(listing, setOf(ShortcutEvent.VOLUME_UP_DOWN)))
    }
}
