package moe.shizuku.manager.adb

import moe.shizuku.manager.utils.DebugSwitchState

/** What automatic pairing does next on the Wireless debugging page while it shows no pairing row. */
internal enum class WirelessPageStep {
    TURN_ON,
    SCROLL,
    WAIT,
}

/**
 * @param isPageShown whether the page is known by its own text: the page before it has switches as well, and may still
 *   be on the screen.
 */
internal fun wirelessPageStep(
    switch: DebugSwitchState,
    isPageShown: Boolean,
    hasOffSwitch: Boolean,
): WirelessPageStep =
    when (switch) {
        ON -> SCROLL
        OFF -> if (hasOffSwitch) TURN_ON else WAIT
        UNKNOWN -> if (isPageShown && hasOffSwitch) TURN_ON else SCROLL
    }
