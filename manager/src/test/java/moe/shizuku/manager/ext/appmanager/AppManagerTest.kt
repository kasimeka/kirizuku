package moe.shizuku.manager.ext.appmanager

import moe.shizuku.manager.ext.manifest.ExtensionId
import org.junit.Assert.assertEquals
import org.junit.Test

class AppManagerTest {
    private fun opened(asked: String): String = AppManager.inPlaceOf(requireNotNull(ExtensionId.parse(asked))).value

    @Test
    fun `an app made for the installer opens App manager`() {
        assertEquals("app-manager", opened("install"))
    }

    @Test
    fun `an app of any other extension opens that extension`() {
        assertEquals("files", opened("files"))
    }
}
