package moe.shizuku.manager.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShellBinderGateTest {

    @Test
    fun `rejects when server binder is absent`() {
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder<String>(binder = null, callerUserId = 0, servedUserIds = setOf(0)),
        )
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder<String>(binder = null, callerUserId = null, servedUserIds = null),
        )
    }

    @Test
    fun `fails closed on unknown caller or unavailable access state`() {
        assertEquals(
            ShellBinderDecision.UnknownCaller,
            decideShellBinder(binder = "live", callerUserId = null, servedUserIds = setOf(0)),
        )
        assertEquals(
            ShellBinderDecision.AccessStateUnavailable,
            decideShellBinder(binder = "live", callerUserId = 0, servedUserIds = null),
        )
    }

    @Test
    fun `rejects callers from unserved users and allows served users`() {
        assertEquals(
            ShellBinderDecision.UserNotServed,
            decideShellBinder(binder = "live", callerUserId = 13, servedUserIds = setOf(0)),
        )
        assertEquals(
            ShellBinderDecision.Allow("live"),
            decideShellBinder(binder = "live", callerUserId = 0, servedUserIds = setOf(0, 10)),
        )
        assertEquals(
            ShellBinderDecision.Allow("live"),
            decideShellBinder(binder = "live", callerUserId = 10, servedUserIds = setOf(0, 10)),
        )
    }

    @Test
    fun `userIdFromUid extracts Android user id and rejects negative uids`() {
        assertNull(userIdFromUid(-1))
        assertEquals(0, userIdFromUid(2000))
        assertEquals(0, userIdFromUid(10432))
        assertEquals(10, userIdFromUid(1_010_432))
        assertEquals(13, userIdFromUid(1_302_000))
    }
}
