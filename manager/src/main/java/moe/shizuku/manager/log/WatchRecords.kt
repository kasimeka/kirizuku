package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class WatchdogTrigger {
    SERVER_DIED,
    SCREEN_UNLOCKED,
    RECOVERY_POLL,
    COOLDOWN_ENDED,
    SERVICE_COMMAND,
    SERVICE_CREATED,
    SHUTDOWN,
    NOTIFICATION_START,
}

enum class WatchdogDecision(val failed: Boolean = false) {
    NOTHING_SHUTTING_DOWN,
    NOTHING_EXPECTED_DEATH,
    NOTHING_STOPPED_ON_PURPOSE,
    WAIT_FOR_HIDING,
    NOTHING_SERVER_RUNNING,
    NOTHING_NOT_ALLOWED_SINCE_BOOT,
    NOTED_SHUTDOWN,
    WATCHING,
    BREAKER_RESET_AND_START,
    SKIP_SHUTTING_DOWN,
    SKIP_DELIBERATE,
    SKIP_NOT_RUN_SINCE_BOOT,
    DEFER_UNTIL_UNLOCK,
    SKIP_BREAKER_OPEN,
    SKIP_ROOT_NOT_GIVEN,
    SKIP_WAITING_FOR_WIFI,
    SKIP_HIDING,
    SKIP_START_IN_FLIGHT,
    SKIP_COOLDOWN,
    SKIP_RESTART_IN_FLIGHT,
    RESTART,
    RESTART_OVER_STALE_CLAIM,
    GIVE_UP(failed = true),
}

/** One watchdog decision: what it saw, what it decided, and how many starts the breaker has counted. */
@Serializable
@SerialName("watchdog")
data class Watchdog(
    val trigger: WatchdogTrigger,
    var seen: ServerState? = null,
    var decision: WatchdogDecision? = null,
    /** Armed: the next unlock or hiding pass tries again. */
    var retryArmed: Boolean = false,
    var breakerAttempts: Int = 0,
    override var error: ErrorClass? = null,
) : Work {
    override val level
        get() = level(error != null || decision?.failed == true)

    override fun readable() =
        describe(
            "watchdog on ${trigger.name.lowercase()}: ${decision?.name?.lowercase() ?: "no decision"}",
            "saw" to seen?.name?.lowercase(),
            "breaker" to breakerAttempts.takeIf { it > 0 },
            "error" to error?.value,
        )
}

enum class RestartRoute {
    DIRECT,
    QUEUED,
    FALLBACK_QUEUED,
}

enum class QueuedStartCancel {
    CANCELLED,
    FAILED,
    NO_WORK_MANAGER,
}

enum class RestartOutcome(val failed: Boolean = false) {
    BACK,
    NOT_BACK(failed = true),
    STOPPED_BY_USER,
}

/** A restart the watchdog made, from the request to whether the server came back. */
@Serializable
@SerialName("watchdog_restart")
data class WatchdogRestart(
    var queuedStart: QueuedStartCancel? = null,
    var route: RestartRoute? = null,
    /** The direct start's failure, which the queued fallback then answered. */
    var directError: ErrorClass? = null,
    var outcome: RestartOutcome? = null,
    override var error: ErrorClass? = null,
) : Work {
    override val level
        get() = level(error != null || outcome?.failed == true)

    override fun readable() =
        describe(
            "watchdog restart: ${outcome?.name?.lowercase() ?: "no outcome"}",
            "route" to route?.name?.lowercase(),
            "direct start failed with" to directError?.value,
            "error" to error?.value,
        )
}

@Serializable
@SerialName("watchdog_service")
data class WatchdogServiceEvent(val what: WatchdogServiceWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

enum class WatchdogServiceWhat(override val text: String, override val failed: Boolean = false) : Happening {
    NOT_FOUND("the watchdog did not start: the platform did not find it", failed = true),
    NOT_FOUND_LOCKED("the watchdog did not start before the unlock: the platform does not see it yet"),
    START_REFUSED("the platform refused to start the watchdog", failed = true),
    ALARM_REPEATED("the backstop alarm fired again within moments, so it was ignored"),
    ALARM_WATCHDOG_OFF("the backstop alarm found the watchdog off"),
    ALARM_REVIVED("the watchdog was not running, so the backstop alarm started it again"),
    ALARM_REVIVE_REFUSED("the watchdog was not running and the platform refused to start it", failed = true),
    BACKSTOP_ARMED("the watchdog's backstop alarm is armed"),
    BACKSTOP_ARM_FAILED("the watchdog's backstop alarm could not be armed", failed = true),
}

enum class LockedBootStep {
    START_AGAIN,
    STOP,
    STOPPED_DELIBERATELY,
    HAND_OVER,
    GIVE_UP,
}

enum class LockedBootEnd(val failed: Boolean = false) {
    RUNNING_AT_HAND_OVER,
    STARTED_NORMALLY_AFTER_UNLOCK,
    LEFT_FOR_UNLOCK,
    STOPPED_DELIBERATELY,
    GAVE_UP(failed = true),
    CANCELLED,
}

/** The start before the first unlock, and the watch that stands in for the watchdog until the unlock. */
@Serializable
@SerialName("locked_boot")
data class LockedBoot(
    val method: StartMethod,
    var starts: Int = 0,
    val steps: Seq<LockedBootStep> = Seq(MAX_STEPS),
    var end: LockedBootEnd? = null,
    override var error: ErrorClass? = null,
) : LongWork {
    override val kind
        get() = WorkKind.LOCKED_BOOT

    override val level
        get() = level(error != null || end?.failed == true)

    override fun cancelled() {
        end = CANCELLED
    }

    override fun readable() =
        describe(
            "start before the unlock: ${end?.name?.lowercase() ?: "no end"}",
            "starts" to starts,
            "steps" to steps.names(LockedBootStep.entries),
            "error" to error?.value,
        )

    companion object {
        /** Bounded by the breaker: it gives up after a handful of starts. */
        const val MAX_STEPS = 12
    }
}

enum class CancelReason {
    STOPPED_BY_USER,
    REPLACED_BY_RESTART,
    NOT_STARTING_IN_TIME,
    ATTEMPT_NOW_FROM_NOTIFICATION,
    CANCELLED_FROM_NOTIFICATION,
}

@Serializable
@SerialName("locked_boot_service")
data class LockedBootServiceEvent(
    val what: LockedBootServiceWhat,
    val reason: CancelReason? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "why" to reason?.name?.lowercase(), "error" to error?.value)
}

enum class LockedBootServiceWhat(override val text: String, override val failed: Boolean = false) : Happening {
    ALREADY_RUNNING("the start before the unlock is already running"),
    SERVICE_REFUSED("the start before the unlock could not start its service", failed = true),
    FOREGROUND_REFUSED("the start before the unlock could not enter the foreground", failed = true),
    CANCELLING("the start before the unlock is being cancelled"),
}
