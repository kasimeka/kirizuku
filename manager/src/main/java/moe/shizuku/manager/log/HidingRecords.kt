package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class HidingSignal {
    DEVELOPER_OPTIONS,
    USB_DEBUGGING,
    WIRELESS_DEBUGGING,
    ACCESSIBILITY,
    PRIVATE_DNS,
    VPN,
}

enum class HidingEnd {
    LEFT,
    CLOSED_BY_USER,
    GRACE_EXPIRED,
    OTHER_APP_LISTED,
    RESTORED_BY_HAND,
    PAUSED,
    DISARMED,
    UNAVAILABLE,
    LISTS_CHANGED,
}

/**
 * One hiding interval for one app: each signal hidden and put back, each write that did not take, and how it ended. Its
 * duration is how long the signals were hidden.
 */
@Serializable
@SerialName("hiding")
data class HidingInterval(
    val app: PackageName,
    val hidden: Flags<HidingSignal> = Flags(),
    val hideFailed: Flags<HidingSignal> = Flags(),
    val restored: Flags<HidingSignal> = Flags(),
    val restoreFailed: Flags<HidingSignal> = Flags(),
    /** Not written back: the remembered value was the hidden one, read mid-hide. */
    val restoreSkipped: Flags<HidingSignal> = Flags(),
    var end: HidingEnd? = null,
    override var error: ErrorClass? = null,
) : LongWork {
    override val kind
        get() = WorkKind.HIDING

    override val level
        get() = level(error != null || !hideFailed.isEmpty() || !restoreFailed.isEmpty())

    override fun readable() =
        describe(
            "hid for ${app.value}, ended: ${end?.name?.lowercase() ?: "no end"}",
            "hidden" to hidden.names(HidingSignal.entries),
            "would not hide" to hideFailed.names(HidingSignal.entries),
            "would not come back" to restoreFailed.names(HidingSignal.entries),
            "error" to error?.value,
        )
}

enum class WatchCause {
    PROCESS_START,
    BOOT_COMPLETED,
    USER_UNLOCKED,
}

@Serializable
@SerialName("hiding_event")
data class HidingEvent(
    val what: HidingWhat,
    val app: PackageName? = null,
    val signal: HidingSignal? = null,
    val count: Int? = null,
    val cause: WatchCause? = null,
    val error: ErrorClass? = null,
    /** A hold's grace, when one starts counting down. */
    val graceMinutes: Int? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(
            what,
            "app" to app?.value,
            "signal" to signal?.name?.lowercase(),
            "count" to count,
            "because" to cause?.name?.lowercase(),
            "grace minutes" to graceMinutes,
            "error" to error?.value,
        )
}

enum class HidingWhat(override val text: String, override val failed: Boolean = false) : Happening {
    WATCH_START_FAILED("the hiding watch could not start", failed = true),
    WATCH_STARTING("the hiding watch is starting"),
    FOREGROUND_READ_FAILED("the app in front could not be read", failed = true),
    ROTATION_PASS_FAILED("the rotation pass failed", failed = true),
    FORCE_DARK_PASS_FAILED("the force dark pass failed", failed = true),
    PASS_FAILED("the hiding pass failed", failed = true),
    RESTARTED_TO_READ_HIDDEN("an app was restarted so it reads the hidden settings"),
    SERVER_ASKED_BACK("nothing is hidden and Shizuku is down, so a start was asked for"),
    SERVER_ASK_FAILED("asking for a start failed", failed = true),
    PRE_LAUNCH_HIDDEN("the settings were hidden before an app launched"),
    PRE_LAUNCH_ATTACHED("the launch watcher is attached"),
    PRE_LAUNCH_BIND_FAILED("the launch watcher could not be bound", failed = true),
    OPEN_HIDDEN_FAILED("an app could not be opened with its settings hidden", failed = true),
    RESTART_NOT_A_PACKAGE("an app was not restarted: not a package name", failed = true),
    RESTART_NO_SHELL("an app was not restarted: there is no shell to do it with", failed = true),
    RESTART_NOTHING_TO_LAUNCH("an app was not restarted: it has nothing to launch", failed = true),
    RESTART_FORCE_STOP_FAILED("an app was not restarted: the force-stop did not succeed", failed = true),
    RESTART_DID_NOT_TAKE("an app's restart did not take", failed = true),
    GRANTS_MISSING("the hiding grants are not in place", failed = true),
    VPN_CLIENT_AMBIGUOUS("a VPN is up and several apps could hold it", failed = true),
    VPN_CLIENT_UNKNOWN("a VPN is up and the app behind it was not identified", failed = true),
    VPN_ASKED_BACK("the VPN app was asked for the tunnel back"),
    REOPEN_HIDE_FAILED("hiding before reopening an app failed", failed = true),
    REOPEN_FAILED("an app could not be reopened", failed = true),
    ACCESSIBILITY_STILL_BOUND("accessibility services were still bound when the app reopened"),
    RESTORE_ACTION_FAILED("the hiding notification's action failed", failed = true),
    LEFTOVER_RESTORED("a signal left hidden was put back"),
    LEFTOVER_RESTORE_FAILED("a signal left hidden would not come back", failed = true),
    FORCE_DARK_RESTARTED("an app was restarted so it picks up force dark"),
    FORCE_DARK_ON("force dark is on"),
    FORCE_DARK_OFF("force dark was let go"),
    HOLD_STARTED("an app left the front and its settings stay hidden for its grace"),
    HOLD_EXPIRED("an app's grace ran out"),
    HOLD_CLOSED_BY_USER("an app's grace ended because it was closed"),
    HOLD_UNLISTED("an app's grace ended because it is on no switched-on list"),
    HOLD_RESTORED_NOW("an app's grace ended with Restore now"),
    HOLD_EXTENDED("an app's grace was given a minute more"),
    HOLD_ALARM_FAILED("the alarm that ends a grace could not be set", failed = true),
}
