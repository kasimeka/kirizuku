package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The short record [LongWork] writes when it begins; its id is the work's. */
@Serializable
@SerialName("begun")
data class Begun(val work: WorkKind) : Record {
    override val level
        get() = Level.INFO

    override fun readable() = "${work.name.lowercase().replace('_', ' ')} began"
}

/** A line of the text log this store replaced, as it was. */
@Serializable
@SerialName("legacy")
data class Legacy(val line: String) : Record {
    override val level
        get() = Level.INFO

    override fun readable() = line
}

@Serializable
@SerialName("log_cleared")
data object LogCleared : Record {
    override val level
        get() = Level.INFO

    override fun readable() = "the log was cleared"
}

/** An exception nothing caught, written before the process dies. */
@Serializable
@SerialName("crash")
data class Crash(
    val thread: String,
    val error: ErrorClass,
    val causes: List<ErrorClass>,
    /** `class.method:line`, innermost first, at most [MAX_FRAMES]. */
    val frames: List<String>,
) : Record {
    override val level
        get() = Level.ERROR

    override fun readable() =
        describe("the app crashed", "thread" to thread, "error" to error.value, "at" to frames.firstOrNull())

    companion object {
        const val MAX_FRAMES = 12
        const val MAX_CAUSES = 3
    }
}

@Serializable
@SerialName("app")
data class AppEvent(val what: AppWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

enum class AppWhat(override val text: String, override val failed: Boolean = false) : Happening {
    PROCESS_STARTED("the app's process started"),
    LOG_SHARE_FAILED("a log could not be shared", failed = true),
    PAIRING_DIALOG_FAILED("the pairing dialog could not be shown", failed = true),
    SETTINGS_PAGE_FAILED("a Settings page could not be opened", failed = true),
    WORK_MANAGER_MISSING("WorkManager is not available in this process", failed = true),
    STEALTH_SAVE_FAILED("the repackaged APK could not be saved", failed = true),
    KISH_EXPORT_FAILED("kish could not be written to the chosen folder", failed = true),
    STEALTH_PREPARE_FAILED("the repackaged APK could not be prepared", failed = true),
    START_FAILURE_DROPPED("a start failure whose cause is gone was dropped"),
    SHELL_OUTPUT_COPY_FAILED("the shell output could not be copied", failed = true),
    POWER_ACTION("a power action was sent"),
    POWER_NOT_RESTORED("the charge limit or the limits of the cores would not go back", failed = true),
}

@Serializable
@SerialName("boot")
data class BootEvent(val what: BootWhat) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = what.text
}

enum class BootWhat(override val text: String, override val failed: Boolean = false) : Happening {
    LOCKED_BOOT_COMPLETED("the phone booted and is still locked"),
    BOOT_COMPLETED("the phone finished booting"),
    LOCKED_START_SKIPPED_STOPPED("no start before the unlock: Shizuku was stopped on purpose"),
    LOCKED_START_SKIPPED_NOT_WANTED("no start before the unlock: start on boot is off"),
    START_SKIPPED_STOPPED("no start: Shizuku was stopped on purpose"),
}

@Serializable
@SerialName("unlock")
data class UnlockEvent(val what: UnlockWhat) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = what.text
}

enum class UnlockWhat(override val text: String, override val failed: Boolean = false) : Happening {
    WAITING("waiting for the user to unlock"),
    UNLOCKED("the user unlocked"),
    START_SKIPPED_STOPPED("no start at the unlock: Shizuku was stopped on purpose"),
    LOCKED_START_STALLED("the start begun before the unlock did not get going, so it was replaced", failed = true),
}

enum class ServerState {
    STARTING,
    CALLED_OFF,
    RUNNING,
    STOPPING,
    EXITING,
    PORT_CLOSING,
    STOPPED,
    CRASHED,
}

@Serializable
@SerialName("server_state")
data class ServerStateChange(val from: ServerState, val to: ServerState) : Record {
    override val level
        get() = level(to == CRASHED)

    override fun readable() = "Shizuku ${from.name.lowercase()} -> ${to.name.lowercase()}"
}

@Serializable
@SerialName("state_machine")
data class StateMachineEvent(val what: StateMachineWhat, val status: Int? = null, val error: ErrorClass? = null) :
    Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "status" to status, "error" to error?.value)
}

enum class StateMachineWhat(override val text: String, override val failed: Boolean = false) : Happening {
    STATUS_BROADCAST_SENT("the status broadcast was sent"),
    STATUS_BROADCAST_FAILED("the status broadcast could not be sent", failed = true),
    LISTENER_FAILED("a state listener failed", failed = true),
    QUEUED_START_DROP_FAILED("the queued start could not be dropped", failed = true),
    USB_LEFT_ON_ONLY_SWITCH("USB debugging was left on: it is the only switch keeping Shizuku running"),
    USB_LEFT_ON_UNTIL_UNLOCK("USB debugging was left on: before the unlock Android drops wireless debugging"),
    DEVELOPER_OPTIONS_HIDE_FAILED("Developer options could not be hidden after the start", failed = true),
    USB_OFF_FAILED("USB debugging could not be turned off after the start", failed = true),
    WIRELESS_OFF_FAILED("wireless debugging could not be turned off after the start", failed = true),
    TOGGLES_OFF_FAILED("the debugging switches could not be turned off", failed = true),
    SERVICE_WENT_AWAY("Shizuku started and then went away again", failed = true),
    BACKGROUND_TASK_FAILED("a background task failed", failed = true),
    BOOT_COUNT_UNREADABLE("whether the phone restarted could not be read, so a stop still holds", failed = true),
}

/** What an app using Shizuku asked of this one, and binder hand-overs. */
@Serializable
@SerialName("client")
data class ClientEvent(val what: ClientWhat, val app: PackageName? = null, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "app" to app?.value, "error" to error?.value)
}

enum class ClientWhat(override val text: String, override val failed: Boolean = false) : Happening {
    USER_SERVICE_SEND_FAILED("a user service could not be sent", failed = true),
    BINDER_TIMEOUT("no binder arrived within 5 seconds", failed = true),
    USER_SERVICE_ATTACH_FAILED("a user service could not be attached", failed = true),
    PROCESSES_FAILED("the client processes could not be listed", failed = true),
    STOP_FAILED("a client process could not be stopped", failed = true),
    ACCESS_UNREADABLE("app access could not be read from Shizuku", failed = true),
    ACCESS_CHANGE_FAILED("app access could not be changed", failed = true),
    PERMISSION_RESULT_FAILED("a permission answer could not be delivered", failed = true),
    BINDER_REQUESTED("an app asked for the binder"),
    BINDER_REQUEST_STARTS_SERVER("an app asked for the binder while Shizuku was down, so a start was asked for"),
    BINDER_REQUEST_NO_START_STOPPED(
        "an app asked for the binder while Shizuku was down, and it was stopped on purpose"
    ),
    BINDER_REQUEST_NO_START_NOT_WANTED("an app asked for the binder while Shizuku was down, and start on boot is off"),
    SHELL_BINDER_UNAVAILABLE("the shell asked for the binder and Shizuku is not running", failed = true),
    SHELL_BINDER_SEND_FAILED("the binder could not be sent to the shell", failed = true),
}
