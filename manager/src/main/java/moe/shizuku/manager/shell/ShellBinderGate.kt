package moe.shizuku.manager.shell

/** Android's per-user UID stride (`UserHandle.PER_USER_RANGE`). */
private const val PER_USER_RANGE = 100_000

sealed interface ShellBinderDecision {
    data object Allow : ShellBinderDecision

    data object ServerStopped : ShellBinderDecision

    data object UserNotServed : ShellBinderDecision
}

fun userIdFromUid(uid: Int): Int = if (uid >= 0) uid / PER_USER_RANGE else 0

fun decideShellBinder(
    hasBinder: Boolean,
    callerUserId: Int,
    servedUserIds: Set<Int>?,
): ShellBinderDecision =
    when {
        !hasBinder -> ShellBinderDecision.ServerStopped
        servedUserIds != null && callerUserId !in servedUserIds -> ShellBinderDecision.UserNotServed
        else -> ShellBinderDecision.Allow
    }
