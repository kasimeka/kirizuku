package moe.shizuku.manager.toolbox.files

import org.junit.Assert.assertEquals
import org.junit.Test

class CommonTypeTest {
    @Test
    fun `files are shared as the narrowest type that covers them`() {
        assertEquals("image/png", commonType(listOf("image/png", "image/png")))
        assertEquals("image/*", commonType(listOf("image/png", "image/jpeg")))
        assertEquals("*/*", commonType(listOf("image/png", "text/plain")))
    }
}
