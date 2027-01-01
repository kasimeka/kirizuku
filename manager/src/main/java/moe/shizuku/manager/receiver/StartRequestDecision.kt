package moe.shizuku.manager.receiver

/** What [ShizukuReceiverStarter.start] does with a request, decided before anything is touched. */
enum class StartDecision {
    /** Go ahead and start. */
    START,

    /** Go ahead and start, before the unlock: never through WorkManager. The start runs in the foreground service. */
    START_LOCKED,

    /** The start cannot be made before the unlock; the unlock asks for it again. */
    DEFER_UNTIL_UNLOCK,

    /** The server is up and nothing asked to replace it. */
    IGNORE_RUNNING,

    /** A start is already under way; this request adds nothing to it. */
    JOIN_IN_FLIGHT,
}

/** Whether the user has unlocked the phone since it booted, and if not, whether the start can be made anyway. */
enum class UnlockState {
    UNLOCKED,

    /** Not unlocked yet, and the start can be made without WorkManager. */
    LOCKED_STARTABLE,

    /** Not unlocked yet, and the start needs WorkManager. */
    LOCKED,
}

/**
 * Whether a request ends a stop: the user's does. Made again once the start before the unlock is over it does not, as
 * the user may have stopped Shizuku since.
 */
internal fun endsStop(isUsers: Boolean, isMadeAgain: Boolean): Boolean = isUsers && !isMadeAgain

/** In another user than the main one, whoever starts by itself leaves it to the kirizuku of the main user. */
internal fun isServed(isRunning: Boolean, isUsers: Boolean, isMainUser: Boolean): Boolean =
    isRunning || (!isUsers && !isMainUser)

/** A root that was refused is not asked for again by itself: any app can ask for a start, as often as it likes. */
internal fun mayAskForRoot(isUsers: Boolean, followsUnlock: Boolean, wasRefused: Boolean): Boolean =
    isUsers || followsUnlock || !wasRefused

/**
 * The order of the checks matters: a running server answers a plain request first, and only then is a start in flight
 * asked about.
 *
 * A start somebody tapped, or the automatic start after a completed pairing, may replace an attempt that is already
 * under way ([replacesInFlight]). The watchdog's forced starts and a boot's start arrive in the same few seconds after
 * a boot, and cancelling a start does not stop the command it has already sent, so a second start running beside the
 * first would have its starter kill the first one's server.
 *
 * Before the first unlock nothing here may reach WorkManager, whose database is in storage that is not readable yet. A
 * start that can be made without it ([UnlockState.LOCKED_STARTABLE]) is made directly or in the foreground service
 * ([StartDecision.START_LOCKED]); one that cannot waits for the unlock.
 */
internal fun decideStart(
    binderAlive: Boolean,
    forceStart: Boolean,
    replacesInFlight: Boolean,
    startInFlight: Boolean,
    unlock: UnlockState = UNLOCKED,
): StartDecision =
    when {
        binderAlive && !forceStart -> IGNORE_RUNNING
        startInFlight && !replacesInFlight -> JOIN_IN_FLIGHT
        unlock == LOCKED_STARTABLE -> START_LOCKED
        unlock == LOCKED -> DEFER_UNTIL_UNLOCK
        else -> START
    }
