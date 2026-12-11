package moe.shizuku.manager.shell

import rikka.shizuku.server.UserAccess

/** Android's per-user UID stride (`UserHandle.PER_USER_RANGE`). */
private const val PER_USER_RANGE = 100_000

@JvmInline
value class UserId(val value: Int) {
    init {
        require(value >= 0) { "user id must be non-negative: $value" }
    }

    companion object {
        fun fromUid(uid: Int): UserId? = if (uid >= 0) UserId(uid / PER_USER_RANGE) else null
    }
}

sealed interface ShellBinderInput<out T> {
    data object ServerStopped : ShellBinderInput<Nothing>

    data object UnknownCaller : ShellBinderInput<Nothing>

    data object AccessUnavailable : ShellBinderInput<Nothing>

    data class Ready<out T>(val binder: T, val access: UserAccess) : ShellBinderInput<T>
}

sealed interface ShellBinderDecision<out T> {
    data class Allow<out T>(val binder: T) : ShellBinderDecision<T>

    data object ServerStopped : ShellBinderDecision<Nothing>

    data object UnknownCaller : ShellBinderDecision<Nothing>

    data object AccessStateUnavailable : ShellBinderDecision<Nothing>

    data object AccessPaused : ShellBinderDecision<Nothing>

    data object UserNotServed : ShellBinderDecision<Nothing>
}

fun <T : Any> decideShellBinder(input: ShellBinderInput<T>): ShellBinderDecision<T> =
    when (input) {
        ShellBinderInput.ServerStopped -> ShellBinderDecision.ServerStopped
        ShellBinderInput.UnknownCaller -> ShellBinderDecision.UnknownCaller
        ShellBinderInput.AccessUnavailable -> ShellBinderDecision.AccessStateUnavailable
        is ShellBinderInput.Ready ->
            when (input.access) {
                UserAccess.OPEN -> ShellBinderDecision.Allow(input.binder)
                UserAccess.PAUSED -> ShellBinderDecision.AccessPaused
                UserAccess.USER_BLOCKED -> ShellBinderDecision.UserNotServed
            }
    }
