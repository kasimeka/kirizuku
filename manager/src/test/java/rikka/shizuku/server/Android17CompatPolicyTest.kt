package rikka.shizuku.server

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import kirizuku.log.ServerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.util.CachedService
import rikka.shizuku.server.util.isCompleteUser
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
