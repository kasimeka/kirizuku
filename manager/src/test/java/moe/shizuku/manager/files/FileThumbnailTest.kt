package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileThumbnailTest {
    @Test
    fun `a path with colons comes back whole`() {
        val thumbnail =
            FileThumbnail(FileThumbnail.Source.IMAGE, modified = 12, size = 34, path = "/sdcard/a:b/12:30.png")

        assertEquals(thumbnail, FileThumbnail.parse(thumbnail.encode()))
    }

    @Test
    fun `what the host did not make is no thumbnail`() {
        listOf("", "/sdcard/a.png", "image:1:2", "image:x:2:/a", "image:1:x:/a", "icon:1:2:/a", "image:1:2:a").forEach {
            assertNull(it, FileThumbnail.parse(it))
        }
    }

    @Test
    fun `the shorter side still fills the picture`() {
        assertEquals(1, FileThumbnail.sampleSize(width = 200, height = 120, side = 144))
        assertEquals(2, FileThumbnail.sampleSize(width = 4000, height = 300, side = 144))
        assertEquals(16, FileThumbnail.sampleSize(width = 4000, height = 3000, side = 144))
    }
}
