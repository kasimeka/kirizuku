package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopButtonTest {
    private val button = sourceOf("HomeScreen", "RowScope.StopButton")

    /** TalkBack offers no action of a disabled button, and Harakiri is the long press of this one. */
    @Test
    fun `without a server the button says so and still offers Harakiri`() {
        assertFalse(button, "disabled()" in button)
        assertTrue(button, "if (!enabled) stateDescription = " in button)
    }

    @Test
    fun `without a server a tap does nothing`() {
        assertTrue(button, "onClick = { if (enabled) onClick() }" in button)
    }
}
