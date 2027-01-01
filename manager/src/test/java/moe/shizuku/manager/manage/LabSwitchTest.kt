package moe.shizuku.manager.manage

import android.service.quicksettings.Tile
import moe.shizuku.manager.R
import moe.shizuku.manager.service.tileState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What every switch outside the app is made of.
 *
 * The three states and the words for them are decided in one place, so the tile and the widget for the same feature
 * cannot say different things. Unknown keeps its own word: a feature whose state could not be read must not be reported
 * as off.
 */
class LabSwitchTest {

    @Test
    fun `each state has one look, and every surface shares it`() {
        assertEquals(LabSwitch.Look.ON, LabSwitch.Look.of(true))
        assertEquals(LabSwitch.Look.OFF, LabSwitch.Look.of(false))
        assertEquals(LabSwitch.Look.UNKNOWN, LabSwitch.Look.of(null))

        assertEquals(R.string.on, LabSwitch.Look.ON.label)
        assertEquals(R.string.off, LabSwitch.Look.OFF.label)
        assertEquals(R.string.lab_state_unavailable, LabSwitch.Look.UNKNOWN.label)
    }

    @Test
    fun `a tap on a state that could not be read turns the switch on`() {
        // Android 17 redacts the debug settings, and a stopped server cannot read them back: the
        // tile and the widget are tapped in exactly that state, and the tap must still do what the
        // home screen's buttons do rather than nothing.
        assertTrue(LabSwitch.tapTurnsOn(null))
        assertTrue(LabSwitch.tapTurnsOn(false))
        assertFalse(LabSwitch.tapTurnsOn(true))
    }

    @Test
    fun `Android passes every tap on a tile on, whatever the state`() =
        assertEquals(
            listOf(Tile.STATE_ACTIVE, Tile.STATE_INACTIVE, Tile.STATE_INACTIVE),
            listOf(LabSwitch.Look.ON, LabSwitch.Look.OFF, LabSwitch.Look.UNKNOWN).map { it.tileState },
        )

    @Test
    fun `every switch has a name and an icon of its own`() {
        val switches = CoreSwitch.entries
        val labels = switches.map { it.label }
        val icons = switches.map { it.image.name }

        assertTrue("a switch without a label", labels.none { it == 0 })
        assertEquals("two switches share a label", labels.size, labels.toSet().size)

        // One mark per switch, named after the Material icon the Toolbox screen draws: a tile is found
        // by its icon in a grid of them, and six hiding settings that all showed the same eye were
        // six tiles nobody could tell apart without reading them.
        assertEquals("two switches share an icon", icons.size, icons.toSet().size)
    }
}
