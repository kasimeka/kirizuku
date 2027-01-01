package moe.shizuku.manager.home

import moe.shizuku.manager.R
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingHelpTest {
    @Test
    fun `the permission is asked for only where it is missing`() {
        val grant = R.string.dialog_adb_pairing_accessibility_grant
        val asking =
            listOf(true, false).filter { isGranted -> grant in pairingHelp(isGranted, isTelevision = false, sdk = 37) }
        assertEquals(listOf(false), asking)
    }

    @Test
    fun `Advanced Protection is told of where Android has it`() {
        val told = R.string.dialog_adb_pairing_advanced_protection
        assertEquals(
            listOf(37),
            listOf(36, 37).filter { sdk -> told in pairingHelp(isGranted = true, isTelevision = false, sdk) },
        )
    }
}
