package moe.shizuku.manager.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.AccessPolicy
import rikka.shizuku.server.UserKind

/** Which kind each Android user is, and how the policy over those kinds moves. */
class AppAccessTest {

    @Test
    fun `user 0 is the main user whatever it carries`() {
        assertEquals(UserKind.MAIN, UserKind.of(0, "android.os.usertype.profile.MANAGED", 0x20))
    }

    @Test
    fun `private and clone profiles are isolated`() {
        assertEquals(UserKind.ISOLATED, UserKind.of(11, "android.os.usertype.profile.PRIVATE", 0))
        assertEquals(UserKind.ISOLATED, UserKind.of(12, "android.os.usertype.profile.CLONE", 0))
    }

    @Test
    fun `OEM copies are isolated by their id, before the managed-profile flag is asked`() {
        assertEquals(UserKind.ISOLATED, UserKind.of(999, null, 0))
        assertEquals(UserKind.ISOLATED, UserKind.of(150, null, 0x20))
        assertEquals(UserKind.ISOLATED, UserKind.of(95, null, 0))
    }

    @Test
    fun `a managed profile is a work profile`() {
        assertEquals(UserKind.WORK_PROFILE, UserKind.of(10, "android.os.usertype.profile.MANAGED", 0))
        assertEquals(UserKind.WORK_PROFILE, UserKind.of(10, null, 0x20))
        // What Android 11 and newer give it: FLAG_PROFILE is 0x1000.
        assertEquals(UserKind.WORK_PROFILE, UserKind.of(10, "android.os.usertype.profile.MANAGED", 0x1030))
    }

    @Test
    fun `anyone else is a secondary user`() {
        assertEquals(UserKind.SECONDARY, UserKind.of(10, "android.os.usertype.full.SECONDARY", 0))
        assertEquals(UserKind.SECONDARY, UserKind.of(94, null, 0))
        assertEquals(UserKind.SECONDARY, UserKind.of(200, null, 0))
    }

    @Test
    fun `by default the main user and work profiles are served, and nothing is paused`() {
        val policy = AccessPolicy.DEFAULT
        assertFalse(policy.paused)
        assertTrue(policy.serves(UserKind.MAIN))
        assertTrue(policy.serves(UserKind.WORK_PROFILE))
        assertFalse(policy.serves(UserKind.SECONDARY))
        assertFalse(policy.serves(UserKind.ISOLATED))
    }

    @Test
    fun `a switchable kind is served and dropped`() {
        val on = AccessPolicy.DEFAULT.withServed(UserKind.ISOLATED, true)
        assertTrue(on.serves(UserKind.ISOLATED))
        assertFalse(on.withServed(UserKind.ISOLATED, false).serves(UserKind.ISOLATED))
    }

    @Test
    fun `of two records the stricter one counts, whichever it is`() {
        val open = AccessPolicy.DEFAULT.withServed(UserKind.ISOLATED, true)
        val strict = AccessPolicy(paused = true, served = setOf(UserKind.MAIN))
        assertEquals(strict, open.and(strict))
        assertEquals(strict, strict.and(open))
        assertEquals(open, open.and(open))
    }

    @Test
    fun `the main user cannot be dropped`() {
        assertThrows(IllegalArgumentException::class.java) { AccessPolicy.DEFAULT.withServed(UserKind.MAIN, false) }
        assertThrows(IllegalArgumentException::class.java) { AccessPolicy(paused = false, served = emptySet()) }
    }

    @Test
    fun `kinds go over the wire by name, and an unknown name is no kind`() {
        UserKind.entries.forEach { assertEquals(it, UserKind.fromWire(it.wire)) }
        assertNull(UserKind.fromWire("guest"))
        assertNull(UserKind.fromWire(null))
    }
}
