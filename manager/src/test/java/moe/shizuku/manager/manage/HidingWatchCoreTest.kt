package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.HidingWatchCore.Hook
import moe.shizuku.manager.manage.HidingWatchCore.RestoreTrigger
import moe.shizuku.manager.manage.HidingWatchCore.WatchDelay
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidingWatchCoreTest {

    private val owner = UserId(0)

    @Test
    fun `without a server the watch sleeps only while no pass could do anything`() {
        fun canWait(
            hasShell: Boolean = false,
            listed: Set<Signal> = setOf(Signal.VPN),
            isAnyHeld: Boolean = false,
            hasPassed: Boolean = true,
        ) = HidingWatchCore.canWaitForServer(hasShell, listed, isAnyHeld, hasPassed)

        assertTrue("only the shell can hide a VPN", canWait())
        assertTrue("nothing is listed", canWait(listed = emptySet()))
        assertFalse("written without the shell", canWait(listed = setOf(Signal.VPN, Signal.DEVELOPER_OPTIONS)))
        assertFalse("something is still to be put back", canWait(isAnyHeld = true))
        assertFalse("the pass is to be tried again", canWait(hasPassed = false))
        assertFalse("there is a server", canWait(hasShell = true))
    }

    @Test
    fun `prefers accessibility restore when enabled and not hidden`() {
        assertEquals(
            RestoreTrigger.Accessibility,
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = true,
                accessibilityHidden = false,
                hasUsageAccess = true,
                hasShell = true,
            ),
        )
    }

    @Test
    fun `falls back to usage poll when accessibility is itself hidden`() {
        assertEquals(
            RestoreTrigger.UsagePoll(HidingWatchCore.RESTORE_POLL_MS),
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = true,
                accessibilityHidden = true,
                hasUsageAccess = true,
                hasShell = true,
            ),
        )
    }

    @Test
    fun `falls back to shell poll when only shell is available`() {
        assertEquals(
            RestoreTrigger.ShellPoll(HidingWatchCore.SHELL_POLL_MS),
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = false,
                accessibilityHidden = false,
                hasUsageAccess = false,
                hasShell = true,
            ),
        )
    }

    @Test
    fun `returns null when no watch source is available`() {
        assertNull(
            HidingWatchCore.selectRestoreTrigger(
                hasAccessibility = false,
                accessibilityHidden = false,
                hasUsageAccess = false,
                hasShell = false,
            )
        )
    }

    @Test
    fun `waits for event while idle with fast-hide hook and no aux work`() {
        assertEquals(
            WatchDelay.WaitForEvent,
            HidingWatchCore.nextWatchDelay(
                holding = false,
                hook = Hook.STARTS,
                hasAuxWork = false,
                trigger = RestoreTrigger.UsagePoll(HidingWatchCore.RESTORE_POLL_MS),
            ),
        )
    }

    @Test
    fun `waits for event while holding with accessibility restore`() {
        assertEquals(
            WatchDelay.WaitForEvent,
            HidingWatchCore.nextWatchDelay(
                holding = true,
                hook = Hook.NONE,
                hasAuxWork = false,
                trigger = Accessibility,
            ),
        )
    }

    @Test
    fun `polls at restore interval while holding without accessibility`() {
        assertEquals(
            WatchDelay.PollAfter(HidingWatchCore.RESTORE_POLL_MS),
            HidingWatchCore.nextWatchDelay(
                holding = true,
                hook = Hook.NONE,
                hasAuxWork = false,
                trigger = RestoreTrigger.UsagePoll(HidingWatchCore.RESTORE_POLL_MS),
            ),
        )
    }

    @Test
    fun `waits for the leave event while holding when the hook reports it`() {
        assertEquals(
            WatchDelay.WaitForEvent,
            HidingWatchCore.nextWatchDelay(
                holding = true,
                hook = Hook.STARTS_AND_LEAVES,
                hasAuxWork = false,
                trigger = RestoreTrigger.UsagePoll(HidingWatchCore.RESTORE_POLL_MS),
            ),
        )
    }

    @Test
    fun `polls while idle when force dark or rotation needs foreground`() {
        assertEquals(
            WatchDelay.PollAfter(HidingWatchCore.IDLE_POLL_MS),
            HidingWatchCore.nextWatchDelay(
                holding = false,
                hook = Hook.STARTS,
                hasAuxWork = true,
                trigger = RestoreTrigger.UsagePoll(HidingWatchCore.RESTORE_POLL_MS),
            ),
        )
    }

    @Test
    fun `a hold's deadline wakes the watch when it is sooner than anything else`() {
        val deadline = WatchDelay.PollAfter(500)
        val poll = WatchDelay.PollAfter(HidingWatchCore.RESTORE_POLL_MS)
        assertEquals(deadline, HidingWatchCore.earliest(WaitForEvent, deadline))
        assertEquals(deadline, HidingWatchCore.earliest(deadline, WaitForEvent))
        assertEquals(deadline, HidingWatchCore.earliest(poll, deadline))
        assertEquals(poll, HidingWatchCore.earliest(poll, WatchDelay.PollAfter(60_000)))
        assertEquals(
            WatchDelay.WaitForEvent,
            HidingWatchCore.earliest(WaitForEvent, WaitForEvent),
        )
    }

    @Test
    fun `fast-hide matches listed package only when not paused`() {
        val app = UserPackage(owner, "com.emcrey.cibpay")
        val listed = setOf(app)
        assertEquals(app, HidingWatchCore.fastHideFor("com.emcrey.cibpay", listed, paused = false, self = owner))
        assertNull(HidingWatchCore.fastHideFor("com.emcrey.cibpay", listed, paused = true, self = owner))
        assertNull(HidingWatchCore.fastHideFor("com.other.app", listed, paused = false, self = owner))
        assertNull(HidingWatchCore.fastHideFor(null, listed, paused = false, self = owner))
    }

    @Test
    fun `a starting package with only another user's copy listed is hidden for that copy`() {
        val work = UserPackage(UserId(13), "com.bank")
        assertEquals(work, HidingWatchCore.fastHideFor("com.bank", setOf(work), paused = false, self = owner))
    }

    @Test
    fun `a starting package listed in this user and another is hidden for this user's copy`() {
        // The hook names only the package; this user's copy is the one usage events can confirm.
        val main = UserPackage(owner, "com.bank")
        val listed = setOf(UserPackage(UserId(13), "com.bank"), main)
        assertEquals(main, HidingWatchCore.fastHideFor("com.bank", listed, paused = false, self = owner))
    }
}
