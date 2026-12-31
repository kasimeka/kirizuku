package rikka.shizuku.server

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import kirizuku.log.ServerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.util.CachedService
import rikka.shizuku.server.util.isCompleteUser
import rikka.shizuku.server.util.platformAnswer
import rikka.shizuku.server.util.preferSingleArgGetUsers

class Android17CompatPolicyTest {

    @Test
    fun `preferSingleArgGetUsers selects single-arg overload before Android 11 and from Android 17`() {
        assertTrue(preferSingleArgGetUsers(29))
        assertFalse(preferSingleArgGetUsers(30))
        assertFalse(preferSingleArgGetUsers(35))
        assertFalse(preferSingleArgGetUsers(36))
        assertTrue(preferSingleArgGetUsers(37))
        assertTrue(preferSingleArgGetUsers(38))
    }

    @Test
    fun `isCompleteUser excludes partial and preCreated users`() {
        assertTrue(isCompleteUser(partial = false, preCreated = false))
        assertFalse(isCompleteUser(partial = true, preCreated = false))
        assertFalse(isCompleteUser(partial = false, preCreated = true))
        assertFalse(isCompleteUser(partial = true, preCreated = true))
    }

    @Test
    fun `managerAttachPermissions grants local network permissions on Android 16 and 17`() {
        assertEquals(listOf(WRITE_SECURE_SETTINGS), managerAttachPermissions(35))
        assertEquals(
            listOf(WRITE_SECURE_SETTINGS, "android.permission.NEARBY_WIFI_DEVICES"),
            managerAttachPermissions(36),
        )
        assertEquals(
            listOf(
                WRITE_SECURE_SETTINGS,
                "android.permission.NEARBY_WIFI_DEVICES",
                "android.permission.ACCESS_LOCAL_NETWORK",
            ),
            managerAttachPermissions(37),
        )
    }

    @Test
    fun `a call that this Android has in another shape is made in that shape`() {
        val answer = platformAnswer(library = { throw NoSuchMethodError("getPackageInfo") }, shaped = { "shaped" })
        assertEquals("shaped", answer)
    }

    @Test
    fun `an app that is not installed, or a call that Android refuses, is no answer and not another shape`() {
        val unasked = { error("the shaped call says that it is unsupported") }
        assertEquals("library", platformAnswer(library = { "library" }, shaped = unasked))
        assertEquals(null, platformAnswer<String>(library = { null }, shaped = unasked))
        assertEquals(null, platformAnswer<String>(library = { throw SecurityException() }, shaped = unasked))
    }

    @Test
    fun `CachedService re-fetches when cached proxy dies`() {
        var generation = 0
        var alive = true
        val service =
            CachedService(
                ask = { "proxy-${++generation}" },
                missing = ServerEvent::UserManagerMissing,
                isAlive = { alive },
            )
        assertEquals("proxy-1", service.get())
        assertEquals("proxy-1", service.get())
        alive = false
        assertEquals("proxy-2", service.get())
        alive = true
        assertEquals("proxy-2", service.get())
    }
}
