package moe.shizuku.manager.toolbox.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@Suppress("SdCardPath")
class FilesBackTest {

    @Test
    fun `back goes up a folder, also from an empty one`() {
        assertEquals("/sdcard/Download", upFrom("/sdcard/Download/empty"))
        assertEquals("/sdcard", upFrom("/sdcard/Download"))
    }

    @Test
    fun `back leaves Files from a root chip's folder`() {
        assertNull(upFrom("/sdcard"))
        assertNull(upFrom("/sdcard/Android/data"))
        assertNull(upFrom("/"))
    }

    @Test
    fun `a folder under a root chip's folder goes up to it`() {
        assertEquals("/sdcard/Android/data", upFrom("/sdcard/Android/data/com.example"))
    }
}
