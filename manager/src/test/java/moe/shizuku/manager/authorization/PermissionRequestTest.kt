package moe.shizuku.manager.authorization

import android.content.pm.ApplicationInfo
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PermissionRequestTest {
    private val installed =
        mapOf(
            UserPackage(UserId(0), "trusted.app") to app(10_001),
            UserPackage(UserId(0), "asking.app") to app(10_002),
            UserPackage(UserId(0), "its.twin") to app(10_002),
            UserPackage(UserId(10), "asking.app") to app(1_010_002),
        )

    private fun app(uid: Int) = ApplicationInfo().also { it.uid = uid }

    private fun named(uid: Int, packageName: String): ApplicationInfo? =
        PermissionRequest(uid, PromptReply(pid = 1, requestCode = 1), packageName).app(installed::get)

    @Test
    fun `the question names an app of the uid that asks, in its own user`() {
        assertEquals(10_002, named(10_002, "asking.app")?.uid)
        assertEquals(10_002, named(10_002, "its.twin")?.uid)
        assertEquals(1_010_002, named(1_010_002, "asking.app")?.uid)
    }

    @Test
    fun `there is no question under the name of another app`() {
        assertNull(named(10_002, "trusted.app"))
        assertNull(named(10_002, "gone.app"))
    }
}
