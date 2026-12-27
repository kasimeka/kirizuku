package moe.shizuku.manager.ext.shortcuts

import androidx.annotation.StringRes
import moe.shizuku.manager.R

/** A button on the side of the phone, with its code in the kernel's input events. */
internal enum class Button(val code: Int) {
    VOLUME_DOWN(0x72),
    VOLUME_UP(0x73),
    POWER(0x74),
}

/** What an extension can listen for: two buttons pressed together. */
internal enum class ShortcutEvent(val pair: Set<Button>, @StringRes val label: Int) {
    POWER_VOLUME_DOWN(setOf(Button.POWER, Button.VOLUME_DOWN), R.string.shortcut_power_volume_down),
    VOLUME_UP_DOWN(setOf(Button.VOLUME_UP, Button.VOLUME_DOWN), R.string.shortcut_volume_up_down);

    val wire: String = name.lowercase()

    companion object {
        fun parse(wire: String?): ShortcutEvent? = entries.firstOrNull { it.wire == wire }
    }
}

internal data class ButtonEvent(val button: Button, val isDown: Boolean, val atMs: Long) {
    companion object {
        private const val UP = 0
        private const val DOWN = 1
        private const val HEX = 16
        private const val MS_PER_S = 1_000
        private val KEY_LINE = Regex("""\[\s*(\d+\.\d+)]\s+0001\s+([0-9a-f]{4})\s+([0-9a-f]{8})\s*""")

        /** A line of `getevent -t <device>`; null for anything but a button going down or up. */
        fun parse(line: String): ButtonEvent? {
            val (seconds, code, value) = KEY_LINE.matchEntire(line)?.destructured ?: return null
            val button = Button.entries.firstOrNull { it.code == code.toInt(HEX) } ?: return null
            val isDown =
                when (value.toLong(HEX).toInt()) {
                    DOWN -> true
                    UP -> false
                    else -> return null
                }
            return ButtonEvent(button, isDown, (seconds.toDouble() * MS_PER_S).toLong())
        }
    }
}

/** The buttons that are down, and since when. */
internal data class HeldButtons(private val downSinceMs: Map<Button, Long> = emptyMap()) {
    data class Step(val held: HeldButtons, val pressed: ShortcutEvent?)

    /** [Step.pressed] once, as the second button of a pair goes down soon enough after the first. */
    fun after(event: ButtonEvent): Step {
        if (!event.isDown) return Step(HeldButtons(downSinceMs - event.button), pressed = null)
        // Some phones report one press on two devices.
        if (event.button in downSinceMs) return Step(this, pressed = null)
        val now = downSinceMs + (event.button to event.atMs)
        val isTogether = now.values.max() - now.values.min() <= TOGETHER_MS_MAX
        return Step(HeldButtons(now), ShortcutEvent.entries.firstOrNull { isTogether && it.pair == now.keys })
    }

    companion object {
        /** Android's own `COMBINE_KEY_DELAY_MILLIS`. */
        const val TOGETHER_MS_MAX = 150L
    }
}

/**
 * The devices in the output of `getevent -p` that have a button of one of the events. One that also reports positions
 * is a touch screen: its power key is a tap that wakes the phone, and reading it would mean reading every touch.
 */
internal fun buttonDevices(listing: String, events: Set<ShortcutEvent>): List<String> {
    val wanted = events.flatMap { it.pair }.map { it.code }.toSet()
    return listing
        .split("add device ")
        .mapNotNull { device ->
            val path = DEVICE_PATH.find(device)?.value
            path?.takeIf { ABSOLUTE_AXES !in device && buttonCodes(device).any { it in wanted } }
        }
        .take(DEVICES_MAX)
}

private fun buttonCodes(device: String): List<Int> =
    device.substringAfter(KEYS, "").substringBefore('(').split(' ', '\n').mapNotNull { it.toIntOrNull(radix = 16) }

private const val KEYS = "KEY (0001):"
private const val ABSOLUTE_AXES = "ABS (0003):"
private const val DEVICES_MAX = 8
private val DEVICE_PATH = Regex("/dev/input/event\\d+")
