package moe.shizuku.manager.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class ShellBinderGateTest {

    @Test
    fun `rejects when server binder is absent`() {
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder(hasBinder = false, callerUserId = 0, servedUserIds = setOf(0)),
        )
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder(hasBinder = false, callerUserId = 0, servedUserIds = null),
        )
    }

    @Test
    fun `rejects callers from unserved users`() {
        assertEquals(
            ShellBinderDecision.UserNotServed,
            decideShellBinder(hasBinder = true, callerUserId = 13, servedUserIds = setOf(0)),
        )
    }

    @Test
    fun `allows served user or legacy null served set when binder is live`() {
        assertEquals(
            ShellBinderDecision.Allow,
            decideShellBinder(hasBinder = true, callerUserId = 0, servedUserIds = setOf(0, 10)),
        )
        assertEquals(
            ShellBinderDecision.Allow,
            decideShellBinder(hasBinder = true, callerUserId = 10, servedUserIds = setOf(0, 10)),
        )
        assertEquals(
            ShellBinderDecision.Allow,
            decideShellBinder(hasBinder = true, callerUserId = 0, servedUserIds = null),
        )
    }

    @Test
    fun `userIdFromUid extracts Android user id`() {
        assertEquals(0, userIdFromUid(2000))
        assertEquals(0, userIdFromUid(10432))
        assertEquals(10, userIdFromUid(1_010_432))
        assertEquals(13, userIdFromUid(1_302_000))
    }
}
