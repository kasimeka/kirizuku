package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.ext.cap.Capability
import org.junit.Assert.assertEquals
import org.junit.Test

class RootAccessTest {
    @Test
    fun `an extension with a part of its permissions as root is shown as one that has root`() {
        val allowed = setOf(Capability.FILES_READ, Capability.FILES_WRITE)
        val parts = listOf(emptySet(), setOf(Capability.FILES_READ), allowed)
        assertEquals(listOf(false, true, true), parts.map { isShownAsRoot(allowed, asRoot = it) })
    }
}
