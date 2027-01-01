package moe.shizuku.manager.service

/** What the start before the unlock does once a run has ended or its server has died; see [decideLockedBootNext]. */
enum class LockedBootNext {
    /** The watchdog is off, or root was refused: the unlock's start is the retry. */
    STOP,

    /** Stopped on purpose (an app's stop intent): nothing starts it again, as with the watchdog. */
    STOPPED_DELIBERATELY,

    /** The user has unlocked: the watchdog and the unlock's start take over. */
    HAND_OVER,

    /** Still locked, and the breaker has room. */
    START_AGAIN,

    /** Still locked, and the breaker opened: the start itself is broken, so the unlock's start is the retry. */
    GIVE_UP,
}

/**
 * The watchdog is not direct-boot aware, so before the unlock this stands in for it, with the same breaker: Android
 * drops wireless debugging without a network then, and a server that dies with it would otherwise wait for the unlock.
 */
internal fun decideLockedBootNext(
    watchdog: Boolean,
    manuallyStopped: Boolean,
    userUnlocked: Boolean,
    breakerOpened: Boolean,
    rootNotGiven: Boolean,
): LockedBootNext =
    when {
        manuallyStopped -> STOPPED_DELIBERATELY
        !watchdog -> STOP
        userUnlocked -> HAND_OVER
        // Every further try would ask for root again.
        rootNotGiven -> STOP
        breakerOpened -> GIVE_UP
        else -> START_AGAIN
    }
