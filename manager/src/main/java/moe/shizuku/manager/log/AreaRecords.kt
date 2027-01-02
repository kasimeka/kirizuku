package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import moe.shizuku.manager.move.MoveStep

/** A secure setting or permission the app wrote or granted for itself, when it did not take, or did. */
@Serializable
@SerialName("settings_write")
data class SettingsWrite(val what: SettingsWriteWhat, val setting: String? = null, val error: ErrorClass? = null) :
    Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "setting" to setting, "error" to error?.value)
}

enum class SettingsWriteWhat(override val text: String, override val failed: Boolean = false) : Happening {
    MAIN_THREAD("a setting could not be written, and the shell fallback cannot run on the main thread", failed = true),
    FAILED("a setting could not be written", failed = true),
    ADB_WITHOUT_DEVELOPER_OPTIONS_FAILED("ADB could not be kept on with Developer options off", failed = true),
    TCP_MODE_ON("TCP mode was turned on"),
    TCP_MODE_OFF("TCP mode was turned off"),
    BATTERY_WHITELIST_FAILED("the battery exemption could not be granted through Shizuku", failed = true),
    PERMISSION_GRANTED("a permission was granted through Shizuku"),
    PERMISSION_GRANT_FAILED("a permission could not be granted through Shizuku", failed = true),
    APP_SETTINGS_FAILED("the app's settings page could not be opened", failed = true),
}

@Serializable
@SerialName("install")
data class InstallEvent(val what: InstallWhat, val app: PackageName? = null, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "app" to app?.value, "error" to error?.value)
}

enum class InstallWhat(override val text: String, override val failed: Boolean = false) : Happening {
    UNREADABLE("an APK to install cannot be read", failed = true),
    INSTALLING("an app is being installed"),
    REFUSED("an install was refused", failed = true),
    INSTALLED("an app was installed"),
    FAILED("an install failed", failed = true),
    INSPECT_FAILED("an APK could not be read", failed = true),
}

@Serializable
@SerialName("update")
data class UpdateEvent(val what: UpdateWhat, val error: ErrorClass? = null, val move: MoveStep? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "step" to move?.name, "error" to error?.value)
}

enum class UpdateWhat(override val text: String, override val failed: Boolean = false) : Happening {
    INSTALLED_THROUGH_SERVER("the update was installed through Shizuku, with no prompt"),
    REBUILD_FAILED("the update could not be rebuilt under this app's name", failed = true),
    SERVER_REFUSED("Shizuku did not install the update", failed = true),
    SERVER_FAILED("Shizuku could not install the update", failed = true),
    SESSION_FAILED("the update could not be handed to Android's installer", failed = true),
    DOWNLOAD_FAILED("the update could not be downloaded", failed = true),
    DIGEST_MISMATCH("the downloaded update does not match the digest GitHub reports", failed = true),
    CHECK_FAILED("the background update check failed", failed = true),
    SCHEDULE_FAILED("background update checks could not be scheduled", failed = true),
    MOVE_STEP_BEGUN("the move to the new package id came to a step"),
    MOVE_STEP_FAILED("a step of the move to the new package id failed", failed = true),
    MOVE_ACCESS_NOT_GIVEN("Shizuku could not give the new app one of the permissions of this one", failed = true),
    HANDOVER_FAILED("the backup could not be handed to the new app", failed = true),
}

@Serializable
@SerialName("firewall")
data class FirewallEvent(
    val what: FirewallWhat,
    val app: PackageName? = null,
    val blocked: Boolean? = null,
    val written: Boolean? = null,
    val readBack: Boolean? = null,
    val count: Int? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(
            what,
            "app" to app?.value,
            "block" to blocked,
            "written" to written,
            "reads blocked" to readBack,
            "count" to count,
            "error" to error?.value,
        )
}

enum class FirewallWhat(override val text: String, override val failed: Boolean = false) : Happening {
    STALE_BLOCK_DROPPED("an app is gone, so its block was dropped"),
    NO_UID("a firewall rule has no uid", failed = true),
    SET_BY_COMMAND("a firewall rule was set through the shell"),
    INTERFACE_REFUSED("the connectivity interface refused a rule", failed = true),
    SET_BY_INTERFACE("a firewall rule was set through the connectivity interface"),
    INTERFACE_UNREACHABLE("the connectivity interface could not be reached", failed = true),
    INTERFACE_CALL_FAILED("the connectivity interface refused the call", failed = true),
    REAPPLY_FAILED("the firewall list could not be put back", failed = true),
    REAPPLIED("the firewall list was put back"),
    WIFI_RULES_REFUSED("the kernel did not take the rules for Wi-Fi", failed = true),
    WIFI_RULES_REAPPLIED("the rules for Wi-Fi were put back"),
}

enum class HoldWhat(override val text: String, override val failed: Boolean = false) : Happening {
    RELEASED("the phone was let online after a restart"),
    NOT_RELEASED("the phone could not be let online after a restart", failed = true),
    ENDED_NEEDS_WIFI("the phone no longer stays offline after a restart, as Shizuku needs Wi-Fi to start"),
}

@Serializable
@SerialName("network_hold")
data class HoldEvent(val what: HoldWhat) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what)
}

@Serializable
@SerialName("wifi")
data class WifiEvent(
    val what: WifiWhat,
    val exitCode: Int? = null,
    val count: Int? = null,
    val total: Int? = null,
    val joined: Boolean? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(what, "exit" to exitCode, "count" to count, "of" to total, "joined" to joined, "error" to error?.value)
}

enum class WifiWhat(override val text: String, override val failed: Boolean = false) : Happening {
    STATUS_UNREADABLE("the Wi-Fi status could not be read", failed = true),
    STATUS_READ("the Wi-Fi status was read"),
    LIST_READ("the saved networks were listed"),
    CONNECT_RADIO_OFF("a network was not joined: the radio is off"),
    CONNECTED("a network was asked to join"),
    ADD_FAILED("a network could not be added", failed = true),
    IMPORTED("networks were imported"),
    FORGOTTEN("a network was forgotten"),
    ALL_FORGOTTEN("every saved network was forgotten"),
    COMMAND_DID_NOT_RUN("a Wi-Fi command did not run", failed = true),
    COMMAND_FAILED("a Wi-Fi command failed", failed = true),
    PASSWORDS_READ_FAILED("the saved Wi-Fi networks could not be read", failed = true),
    BACKUP_UNREADABLE("a Wi-Fi backup could not be read", failed = true),
}

@Serializable
@SerialName("activities")
data class ActivitiesEvent(val what: ActivitiesWhat, val component: String? = null, val error: ErrorClass? = null) :
    Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "target" to component, "error" to error?.value)
}

enum class ActivitiesWhat(override val text: String, override val failed: Boolean = false) : Happening {
    STARTED("an activity was started"),
    INTENT_STARTED("an intent was started"),
    STARTED_IN_USER("another user's activity was started through the shell"),
    REFUSED_IN_USER("starting another user's activity was refused", failed = true),
    BROADCAST_AS_SHELL("a broadcast was sent as the shell"),
    BROADCAST_FROM_APP("a broadcast was sent from the app"),
    ASSISTANT_NOT_SAVED("the assistant could not be written down, so it is not swapped", failed = true),
    ELEVATED_ASKED("the system was asked to start an activity"),
    ELEVATED_NOT_ASKED("the assist request could not be made", failed = true),
    ELEVATED_FAILED("the elevated launch failed", failed = true),
    ASSIST_IN_PROCESS("the system was asked for an assist in-process"),
    ASSIST_STARTED_IN_PROCESS("an assist was started in-process"),
    ASSIST_THROUGH_SHELL("the system was asked for an assist through the shell"),
    ASSISTANT_RESTORE_FAILED("putting the assistant back failed", failed = true),
    ASSISTANT_RESTORED("the assistant is back where it was"),
    LAUNCH_UNFINISHED("an activity launch did not finish, so the assistant is being put back", failed = true),
}

@Serializable
@SerialName("labs")
data class LabsEvent(val what: LabsWhat, val feature: String? = null, val app: PackageName? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "feature" to feature, "app" to app?.value)
}

enum class LabsWhat(override val text: String, override val failed: Boolean = false) : Happening {
    SETTING_MAIN_THREAD(
        "a setting could not be written, and the shell fallback cannot run on the main thread",
        failed = true,
    ),
    TOGGLE_FAILED("an app's switch would not change", failed = true),
    BULK_TOGGLE_FAILED("an app's switch would not change in a bulk change", failed = true),
    ROTATION_MODE_FAILED("an app's rotation would not change", failed = true),
    ROTATION_SWITCH_FAILED("forced rotation could not be switched", failed = true),
}

@Serializable
@SerialName("ringer_lock")
data class RingerLockEvent(
    val what: RingerLockWhat,
    val cause: WatchCause? = null,
    val held: Int? = null,
    val current: Int? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(what, "because" to cause?.name?.lowercase(), "held" to held, "now" to current, "error" to error?.value)
}

enum class RingerLockWhat(override val text: String, override val failed: Boolean = false) : Happening {
    START_FAILED("the sound lock could not start", failed = true),
    STARTING("the sound lock is starting"),
    PUTTING_BACK("the ringer mode changed while locked, so it is being put back"),
    PUT_BACK_FAILED("the ringer mode could not be put back, so it is tried once more", failed = true),
    SET_FAILED("the ringer mode could not be set", failed = true),
}

@Serializable
@SerialName("extension")
data class ExtensionEvent(
    val what: ExtensionWhat,
    val extension: String,
    val detail: String? = null,
    val slice: String? = null,
    val method: String? = null,
    val hook: String? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(
            what,
            "extension" to extension,
            "slice" to slice,
            "method" to method,
            "hook" to hook,
            "detail" to detail,
        )
}

enum class ExtensionWhat(override val text: String, override val failed: Boolean = false) : Happening {
    LOADED("an extension loaded"),
    UNLOADED("an extension unloaded"),
    LOAD_FAILED("an extension failed to load", failed = true),
    RUNTIME_ERROR("an extension raised a runtime error", failed = true),
    BUDGET_EXCEEDED("an extension exceeded its execution budget", failed = true),
    SLOWED("an extension was slowed down"),
    HOST_CALL_FAILED("an extension host call failed", failed = true),
    PERMISSION_PROMPTED("an extension requested a permission"),
    PERMISSION_GRANTED("an extension permission was granted"),
    PERMISSION_DENIED("an extension permission was denied", failed = true),
    HOOK_FAILED("an extension hook failed", failed = true),
    SHORTCUTS_FAILED("listening for button shortcuts failed", failed = true),
    FOREGROUND_FAILED("watching which app is in front failed", failed = true),
    SETTINGS_FAILED("watching Android's settings failed", failed = true),
    ACCESS_LOG_FAILED("keeping the log of what apps do failed", failed = true),
    APPS_CHANGED("an extension changed apps"),
    INSTALLED("an extension was installed"),
    REMOVED("an extension was removed"),
}

/** A logcat capture from the log screen. */
@Serializable
@SerialName("capture")
data class CaptureEvent(val what: CaptureWhat, val kilobytes: Long? = null, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "kB" to kilobytes, "error" to error?.value)
}

enum class CaptureWhat(override val text: String, override val failed: Boolean = false) : Happening {
    STARTED("a logcat capture started"),
    READ_FAILED("the capture stopped reading", failed = true),
    STOPPED("the capture stopped"),
    STOPPED_SIZE("the capture stopped at its size limit"),
    STOPPED_TIME("the capture stopped at its time limit"),
    STOPPED_ENDED("the capture ended by itself"),
}

@Serializable
@SerialName("files")
data class FilesEvent(val what: FilesWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

enum class FilesWhat(override val text: String, override val failed: Boolean = false) : Happening {
    BIND_FAILED("the privileged file service could not be bound", failed = true),
    BIND_TIMEOUT("the privileged file service did not bind in time", failed = true),
    NO_PREVIEW("a file has no preview"),
}

/** Commands run through Shizuku. Never the command itself, which can carry anything. */
@Serializable
@SerialName("shell")
data class ShellEvent(
    val what: ShellWhat,
    val exitCode: Int? = null,
    val error: ErrorClass? = null,
    val user: Int? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "exit" to exitCode, "error" to error?.value, "user" to user)
}

enum class ShellWhat(override val text: String, override val failed: Boolean = false) : Happening {
    COMMAND_FAILED("a shell command through Shizuku failed", failed = true),
    PROCESS_FAILED("a shell process could not be started through Shizuku", failed = true),
    SESSION_COMMAND_FAILED("a terminal command failed", failed = true),
    PACKAGES_FROM_APP("there is no shell to list the packages, so the app listed its own"),
    PACKAGES_FAILED("the packages could not be listed", failed = true),
    USERS_FAILED("the device's users could not be listed", failed = true),
}

@Serializable
@SerialName("accessibility")
data class AccessibilityListEvent(val what: AccessibilityWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

enum class AccessibilityWhat(override val text: String, override val failed: Boolean = false) : Happening {
    LIST_WRITE_FAILED("the accessibility list could not be written through the shell", failed = true),
    KEEP_ALIVE_START_FAILED("the accessibility keep-alive could not start", failed = true),
    CHECK_FAILED("the accessibility check failed", failed = true),
    PINNED_RESTORED("a pinned accessibility service was put back"),
}
