package moe.shizuku.manager.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.AccessPolicy
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.DeviceUser
import rikka.shizuku.server.UserAccess
import rikka.shizuku.server.UserKind

class ShellBinderGateTest {

    @Test
    fun `fails closed when server is stopped, caller is unknown, or access state is unavailable`() {
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder<String>(ShellBinderInput.ServerStopped),
        )
        assertEquals(
            ShellBinderDecision.UnknownCaller,
            decideShellBinder<String>(ShellBinderInput.UnknownCaller),
        )
        assertEquals(
            ShellBinderDecision.AccessStateUnavailable,
            decideShellBinder<String>(ShellBinderInput.AccessUnavailable),
        )
    }

    @Test
    fun `enforces paused and blocked user access exhaustively`() {
        assertEquals(
            ShellBinderDecision.AccessPaused,
            decideShellBinder(ShellBinderInput.Ready("live", UserAccess.PAUSED)),
        )
        assertEquals(
            ShellBinderDecision.UserNotServed,
            decideShellBinder(ShellBinderInput.Ready("live", UserAccess.USER_BLOCKED)),
        )
        assertEquals(
            ShellBinderDecision.Allow("live"),
            decideShellBinder(ShellBinderInput.Ready("live", UserAccess.OPEN)),
        )
    }

    @Test
    fun `AccessState accessForUser enforces pause and served user kinds`() {
        val users = listOf(DeviceUser(0, "Owner", UserKind.MAIN), DeviceUser(13, "Secondary", UserKind.SECONDARY))
        val openState = AccessState(AccessPolicy(paused = false, served = setOf(UserKind.MAIN)), users)
        val pausedState = AccessState(AccessPolicy(paused = true, served = setOf(UserKind.MAIN)), users)

        assertEquals(UserAccess.OPEN, openState.accessForUser(0))
        assertEquals(UserAccess.USER_BLOCKED, openState.accessForUser(13))
        assertEquals(UserAccess.USER_BLOCKED, openState.accessForUser(99))
        assertEquals(UserAccess.PAUSED, pausedState.accessForUser(0))
    }

    @Test
    fun `UserId fromUid extracts Android user id and rejects negative uids`() {
        assertNull(UserId.fromUid(-1))
        assertEquals(UserId(0), UserId.fromUid(2000))
        assertEquals(UserId(0), UserId.fromUid(10432))
        assertEquals(UserId(10), UserId.fromUid(1_010_432))
        assertEquals(UserId(13), UserId.fromUid(1_302_000))
    }
}
