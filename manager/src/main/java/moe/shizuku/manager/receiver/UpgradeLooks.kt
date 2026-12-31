package moe.shizuku.manager.receiver

import rikka.shizuku.server.UPGRADE_END_MS_MAX

private const val ONLINE_UPGRADE_GRACE_MS = 2500L

/** The old server sees the update at about the time this app hears of it. */
private const val UPGRADE_NOTICE_SLACK_MS = 1000L

/** When to look for the server, counted from the update: once it was replaced, and once an old one must have ended. */
internal val UPGRADE_LOOKS_MS = listOf(ONLINE_UPGRADE_GRACE_MS, UPGRADE_END_MS_MAX + UPGRADE_NOTICE_SLACK_MS)

/** Whether the server is down at one of [looksMs], waiting for no more of them once it is. */
internal suspend fun isDownAtALook(looksMs: List<Long>, isUp: () -> Boolean, wait: suspend (Long) -> Unit): Boolean =
    (listOf(0L) + looksMs)
        .zipWithNext { last, next -> next - last }
        .any {
            wait(it)
            !isUp()
        }
