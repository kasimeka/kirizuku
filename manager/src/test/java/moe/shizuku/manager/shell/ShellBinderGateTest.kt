package moe.shizuku.manager.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rikka.shizuku.server.Access
import rikka.shizuku.server.AccessPolicy
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.DeviceUser
import rikka.shizuku.server.UserKind

class ShellBinderGateTest {

    @Test
    fun `rejects when server binder is absent`() {
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder<String>(binder = null, callerUserId = 0, access = Access.Open),
        )
        assertEquals(
            ShellBinderDecision.ServerStopped,
            decideShellBinder<String>(binder = null, callerUserId = null, access = null),
        )
    }

    @Test
    fun `fails closed on unknown caller or unavailable access state`() {
        assertEquals(
            ShellBinderDecision.UnknownCaller,
            decideShellBinder(binder = "live", callerUserId = null, access = Access.Open),
        )
        assertEquals(
            ShellBinderDecision.AccessStateUnavailable,
            decideShellBinder(binder = "live", callerUserId = 0, access = null),
        )
    }

    @Test
    fun `enforces paused and blocked user access exhaustively`() {
        assertEquals(
            ShellBinderDecision.AccessPaused,
            decideShellBinder(binder = "live", callerUserId = 0, access = Access.Paused),
        )
        assertEquals(
            ShellBinderDecision.UserNotServed,
            decideShellBinder(binder = "live", callerUserId = 13, access = Access.UserBlocked),
        )
        assertEquals(
            ShellBinderDecision.Allow("live"),
            decideShellBinder(binder = "live", callerUserId = 0, access = Access.Open),
        )
    }

    @Test
    fun `AccessState accessForUser enforces pause and served user kinds`() {
        val users = listOf(DeviceUser(0, "Owner", UserKind.MAIN), DeviceUser(13, "Secondary", UserKind.SECONDARY))
        val openState = AccessState(AccessPolicy(paused = false, served = setOf(UserKind.MAIN)), users)
        val pausedState = AccessState(AccessPolicy(paused = true, served = setOf(UserKind.MAIN)), users)

        assertEquals(Access.Open, openState.accessForUser(0))
        assertEquals(Access.UserBlocked, openState.accessForUser(13))
        assertEquals(Access.UserBlocked, openState.accessForUser(99))
        assertEquals(Access.Paused, pausedState.accessForUser(0))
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
