package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeBitsTest {
    @Test
    fun kindOfDecodesAllPosixFileTypes() {
        assertEquals(ModeBits.EntryKind.REGULAR_FILE, ModeBits.kindOf(0x81A4))
        assertEquals(ModeBits.EntryKind.DIRECTORY, ModeBits.kindOf(0x41ED))
        assertEquals(ModeBits.EntryKind.SYMLINK, ModeBits.kindOf(0xA1FF))
        assertEquals(ModeBits.EntryKind.SOCKET, ModeBits.kindOf(0xC1FF))
        assertEquals(ModeBits.EntryKind.FIFO, ModeBits.kindOf(0x11A4))
        assertEquals(ModeBits.EntryKind.BLOCK_DEVICE, ModeBits.kindOf(0x61B0))
        assertEquals(ModeBits.EntryKind.CHAR_DEVICE, ModeBits.kindOf(0x21B6))
    }

    @Test
    fun symbolicAndOctalRoundTripStandardAndSpecialBits() {
        assertEquals("-rw-r--r--", ModeBits.toSymbolic(0x81A4))
        assertEquals("0644", ModeBits.toOctalString(0x81A4))
        assertEquals("drwxr-xr-x", ModeBits.toSymbolic(0x41ED))
        assertEquals("0755", ModeBits.toOctalString(0x41ED))
        assertEquals("-rwsr-xr-t", ModeBits.toSymbolic(0x8BED))
        assertEquals("5755", ModeBits.toOctalString(0x8BED))
    }

    @Test
    fun matrixRebuildsExactPermissionBits() {
        val matrix = ModeBits.matrixOf(0x41ED)
        assertTrue(matrix.ownerRead && matrix.ownerWrite && matrix.ownerExec)
        assertEquals(0x01ED, matrix.toPermBits())
        assertEquals(0x01ED, ModeBits.parseOctal("755"))
        assertNull(ModeBits.parseOctal("999"))
        assertNull(ModeBits.parseOctal(""))
    }
}
