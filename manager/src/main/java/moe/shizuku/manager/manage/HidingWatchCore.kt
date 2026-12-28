package moe.shizuku.manager.manage

import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/**
 * Pure decision core for the hybrid event-driven hiding watch.
 *
 * Hiding on launch is triggered synchronously by [HidingActivityWatcher] (`IActivityController`) before the app's
 * `onCreate` runs. Restoring when the app leaves survives `shizuku_server` exiting by using
 * [RestoreTrigger.Accessibility] when available, or in-process [RestoreTrigger.UsagePoll] / [RestoreTrigger.ShellPoll]
 * only while needed.
 */
object HidingWatchCore {

    const val RESTORE_POLL_MS = 2_000L
    const val IDLE_POLL_MS = 1_200L
    const val SHELL_POLL_MS = 1_200L

    sealed interface RestoreTrigger {
        data object Accessibility : RestoreTrigger

        data class UsagePoll(val intervalMs: Long) : RestoreTrigger

        data class ShellPoll(val intervalMs: Long) : RestoreTrigger
    }

    /** What the activity hook wakes the watch for: a listed app starting, and with the observer, one leaving. */
    enum class Hook {
        NONE,
        STARTS,
        STARTS_AND_LEAVES,
    }

    sealed interface WatchDelay {
        data object WaitForEvent : WatchDelay

        data class PollAfter(val delayMs: Long) : WatchDelay
    }

    fun selectRestoreTrigger(
        hasAccessibility: Boolean,
        accessibilityHidden: Boolean,
        hasUsageAccess: Boolean,
        hasShell: Boolean,
    ): RestoreTrigger? =
        when {
            hasAccessibility && !accessibilityHidden -> Accessibility
            hasUsageAccess -> RestoreTrigger.UsagePoll(RESTORE_POLL_MS)
            hasShell -> RestoreTrigger.ShellPoll(SHELL_POLL_MS)
            else -> null
        }

    fun nextWatchDelay(holding: Boolean, hook: Hook, hasAuxWork: Boolean, trigger: RestoreTrigger): WatchDelay =
        when {
            // A hook that reports leaving wakes the watch when the app goes, so holding needs no poll.
            holding && hook != STARTS_AND_LEAVES ->
                when (trigger) {
                    Accessibility -> WaitForEvent
                    is UsagePoll -> WatchDelay.PollAfter(trigger.intervalMs)
                    is ShellPoll -> WatchDelay.PollAfter(trigger.intervalMs)
                }

            hook != NONE && !hasAuxWork -> WaitForEvent

            trigger is Accessibility && !hasAuxWork -> WaitForEvent

            else -> WatchDelay.PollAfter(IDLE_POLL_MS)
        }

    /**
     * Whether the watch may sleep until the server is back: when no pass can do anything before. The VPN alone is
     * hidden through the shell, everything else with a permission of this app's own.
     */
    fun canWaitForServer(hasShell: Boolean, listed: Set<Signal>, isAnyHeld: Boolean, hasPassed: Boolean): Boolean =
        !hasShell && hasPassed && !isAnyHeld && (listed - Signal.VPN).isEmpty()

    /** The sooner of two waits; waiting for an event is the latest of all. */
    fun earliest(a: WatchDelay, b: WatchDelay): WatchDelay =
        when (a) {
            WaitForEvent -> b
            is PollAfter ->
                when (b) {
                    WaitForEvent -> a
                    is PollAfter -> if (a.delayMs <= b.delayMs) a else b
                }
        }

    /**
     * The listed copy to hide for as [packageName] starts, or null. The hook names no user, so this user's copy is
     * guessed first; a wrong guess is released once the foreground names the copy that came up.
     */
    fun fastHideFor(packageName: String?, listed: Set<UserPackage>, paused: Boolean, self: UserId): UserPackage? {
        if (paused || packageName == null) return null
        val copies = listed.filter { it.packageName == packageName }
        return copies.firstOrNull { it.user == self } ?: copies.minByOrNull { it.user.value }
    }
}
