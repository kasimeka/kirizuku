package moe.shizuku.manager.authorization

import kotlin.time.Duration.Companion.milliseconds

/** What it takes to see that a prompt came up under a moving finger. */
private val SEEN_AFTER = 600.milliseconds

/** Whether a tap was on its way before the prompt could be seen; both on the clock that cannot be set. */
internal fun isTooEarly(shownAtMs: Long, tappedAtMs: Long): Boolean = (tappedAtMs - shownAtMs).milliseconds < SEEN_AFTER
