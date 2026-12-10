package moe.shizuku.manager.server

import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.managerPackageOf

/** The server reads the manager's package off the APK it was started from, a hidden copy's included. */
class ManagerPackageTest {

    @Test
    fun `the package is the APK folder's name before its suffix`() {
        assertEquals(
            "moe.shizuku.privileged.api",
            managerPackageOf("/data/app/~~abc==/moe.shizuku.privileged.api-XyZ1_2==/base.apk"),
        )
        assertEquals("com.example.hidden", managerPackageOf("/data/app/com.example.hidden-1/base.apk"))
    }

    @Test
    fun `a folder with no suffix is the package`() {
        assertEquals("com.example", managerPackageOf("/data/app/com.example/base.apk"))
    }

    @Test
    fun `a path that names no folder names no package`() {
        assertEquals(null, managerPackageOf(null))
        assertEquals(null, managerPackageOf("base.apk"))
        assertEquals(null, managerPackageOf("/base.apk"))
    }
}
