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
}
