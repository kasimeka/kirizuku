package moe.shizuku.manager.users

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuSystemApis
import rikka.shizuku.server.UserKind

/** Whether a user's apps can run now: a paused profile keeps its apps but starts none, a stopped user runs nothing. */
enum class UserState {
    RUNNING,
    PAUSED,
    STOPPED,
}

/** A user on the device as the lists show it; [name] is null where the system gives none. */
data class AppUser(val id: UserId, val name: String?, val kind: UserKind, val state: UserState)

// UserInfo.FLAG_QUIET_MODE, hidden from the SDK: a profile whose apps were switched off.
private const val FLAG_QUIET_MODE = 0x80

/**
 * [startedState] is what `cmd activity get-started-user-state` printed (`RUNNING_UNLOCKED`, `STOPPING`, `User is not
 * started: N`, …), or null when it could not be read: running is assumed then, so a failed read refuses nothing.
 */
fun appUser(id: Int, name: String?, userType: String?, flags: Int, startedState: String?): AppUser {
    val state =
        when {
            flags and FLAG_QUIET_MODE != 0 -> UserState.PAUSED
            startedState == null -> UserState.RUNNING
            startedState.startsWith("RUNNING_") || startedState == "BOOTING" -> UserState.RUNNING
            else -> UserState.STOPPED
        }
    return AppUser(UserId(id), name?.takeIf { it.isNotBlank() }, UserKind.of(id, userType, flags), state)
}

/** A user nothing could be read about: no name, and running, so nothing is refused on its account. */
fun unreadUser(id: UserId): AppUser = AppUser(id, null, UserKind.of(id.value, null, 0), UserState.RUNNING)

/** A user not read is taken as running, as [unreadUser] is: nothing is refused on its account. */
fun Map<UserId, AppUser>.stateOf(user: UserId): UserState = this[user]?.state ?: UserState.RUNNING

/** The user running kirizuku alone when the list could not be read, or read as empty. */
fun usersOrSelf(read: List<AppUser>?, self: UserId): List<AppUser> =
    read?.takeIf { it.isNotEmpty() } ?: listOf(unreadUser(self))

/** The device's users, read as the shell. Not cached: a profile is paused, resumed or added while kirizuku runs. */
object Users {

    private val knownState = MutableStateFlow<Map<UserId, AppUser>>(emptyMap())

    /** The users as last read, for labels drawn without asking the shell again; empty until a read succeeds. */
    val known: StateFlow<Map<UserId, AppUser>> = knownState.asStateFlow()

    fun all(shell: Shell = ShizukuShell): List<AppUser> = usersOrSelf(allOrNull(shell), UserId.self())

    /** Null when Shizuku is down or the hidden API fails in any way, a NoSuchMethodError on a changed ROM included. */
    fun allOrNull(shell: Shell = ShizukuShell): List<AppUser>? {
        if (!ShizukuStateMachine.isRunning()) return null
        return runCatching {
                ShizukuSystemApis.getUsersAsShell().map {
                    appUser(it.id, it.name, it.userType, it.flags, startedState(it.id, shell))
                }
            }
            .onSuccess { users -> knownState.value = users.associateBy { it.id } }
            .onFailure { Log.event(ShellEvent(USERS_FAILED, error = ErrorClass.of(it))) }
            .getOrNull()
    }

    /**
     * One user's record. Success with null means the user does not exist, the only confirmation records for it can be
     * pruned on; a failed lookup keeps them.
     */
    fun lookup(id: UserId, shell: Shell = ShizukuShell): Result<AppUser?> {
        if (!ShizukuStateMachine.isRunning()) return Result.failure(IllegalStateException("Shizuku is not running"))
        return runCatching {
            ShizukuSystemApis.getUserInfoAsShell(id.value)?.let {
                appUser(it.id, it.name, it.userType, it.flags, startedState(it.id, shell))
            }
        }
    }

    /**
     * The users among [named] that are confirmed gone. Reads the device's users only when a record names someone other
     * than the user running kirizuku, so a device with one user asks nothing.
     */
    fun deletedAmong(named: Set<UserId>, shell: Shell = ShizukuShell): Set<UserId> {
        val self = UserId.self()
        if (named.all { it == self }) return emptySet()
        val listed = allOrNull(shell)?.mapTo(mutableSetOf()) { it.id }.orEmpty()
        return deletedUsers(named, listed, self) { lookup(it, shell) }
    }

    private fun startedState(id: Int, shell: Shell): String? = shell.output("cmd activity get-started-user-state $id")
}
