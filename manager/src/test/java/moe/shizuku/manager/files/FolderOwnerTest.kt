package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderOwnerTest {
    @Test
    fun `what is new can be read by those who read its folder`() {
        val expected =
            mapOf(
                "/data/data/a.b/files" to NewModes.PRIVATE,
                "/data/adb" to NewModes.PRIVATE,
                "/data/adb/modules/m/system/etc" to NewModes.PUBLIC,
                "/data/adb/modulesx" to NewModes.PRIVATE,
                "/system/etc" to NewModes.PUBLIC,
                "/database" to NewModes.PUBLIC,
                "/data/media/0" to null,
                "/storage/emulated/0" to null,
                "/mnt/media_rw/card" to null,
            )
        assertEquals(expected, expected.mapValues { (folder, _) -> FolderOwner.modesIn(folder) })
    }
}
