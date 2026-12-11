package moe.shizuku.manager.shell

/** Android's per-user UID stride (`UserHandle.PER_USER_RANGE`). */
private const val PER_USER_RANGE = 100_000

sealed interface ShellBinderDecision<out T> {
    data class Allow<out T>(val binder: T) : ShellBinderDecision<T>

    data object ServerStopped : ShellBinderDecision<Nothing>

    data object UnknownCaller : ShellBinderDecision<Nothing>

    data object AccessStateUnavailable : ShellBinderDecision<Nothing>

    data object UserNotServed : ShellBinderDecision<Nothing>
}

fun userIdFromUid(uid: Int): Int? = if (uid >= 0) uid / PER_USER_RANGE else null

fun <T : Any> decideShellBinder(
    binder: T?,
    callerUserId: Int?,
    servedUserIds: Set<Int>?,
): ShellBinderDecision<T> =
    when {
        binder == null -> ShellBinderDecision.ServerStopped
        callerUserId == null -> ShellBinderDecision.UnknownCaller
        servedUserIds == null -> ShellBinderDecision.AccessStateUnavailable
        callerUserId !in servedUserIds -> ShellBinderDecision.UserNotServed
        else -> ShellBinderDecision.Allow(binder)
    }
