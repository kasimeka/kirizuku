package moe.shizuku.manager.manage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the two permissions an app needs: `apps.manage_kirizuku` for these, `apps.manage` for the others. */
class OwnAppsTest {
    private val own = "a.hidden.copy"

    private fun isOwnApp(name: String, applicationClass: String? = null, opensOwnApp: Boolean = false) =
        isOwnApp(name, own, PackageMarks(applicationClass, opensOwnApp))

    @Test
    fun `kirizuku is itself under its own name, the first one and any other`() {
        assertTrue(isOwnApp(own))
        assertTrue(isOwnApp("moe.shizuku.privileged.api"))
        assertTrue(isOwnApp("another.hidden.copy", applicationClass = "moe.shizuku.manager.ShizukuApplication"))
    }

    @Test
    fun `an extension's app and the shell app belong to kirizuku`() {
        assertTrue(isOwnApp("a.hidden.copy.ext_files", opensOwnApp = true))
        assertTrue(isOwnApp("com.android.shell"))
    }

    @Test
    fun `any other app does not, known or not`() {
        assertFalse(isOwnApp("com.bank", applicationClass = "com.bank.App"))
        assertFalse(isOwnApp("a.hidden.copying"))
        assertFalse(isOwnApp("com.bank", own, null))
    }
}
