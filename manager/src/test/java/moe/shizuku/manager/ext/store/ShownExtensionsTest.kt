package moe.shizuku.manager.ext.store

import moe.shizuku.manager.ext.manifest.ExtensionId
import org.junit.Assert.assertEquals
import org.junit.Test

class ShownExtensionsTest {
    private val id = checkNotNull(ExtensionId.parse("shown-twice"))

    @Test
    fun `one that was opened twice is open until both pages are closed`() {
        ShownExtensions.opened(id)
        ShownExtensions.opened(id)
        ShownExtensions.closed(id)
        assertEquals(true, id in ShownExtensions)
        ShownExtensions.closed(id)
        assertEquals(false, id in ShownExtensions)
        ShownExtensions.closed(id)
        assertEquals(false, id in ShownExtensions)
    }
}
