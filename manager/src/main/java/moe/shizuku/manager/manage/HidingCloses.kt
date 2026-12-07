package moe.shizuku.manager.manage

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import moe.shizuku.manager.ShizukuApplication

object HidingCloses {

    /** Needs DUMP, without which the exit records come back empty. */
    fun closedByUserSince(packageName: String, sinceMillis: Long): Boolean =
        userCloseSince(packageName, sinceMillis) != null

    private fun userCloseSince(packageName: String, sinceMillis: Long): Long? {
        if (sinceMillis == 0L) return null

        return runCatching {
                val manager =
                    ShizukuApplication.application.getSystemService(ActivityManager::class.java) ?: return null
                val exits =
                    manager
                        .getHistoricalProcessExitReasons(packageName, 0, EXIT_RECORDS)
                        .filter { info -> info.reason == ApplicationExitInfo.REASON_USER_REQUESTED }
                        .map { it.timestamp }
                // A restart's force-stop is recorded as the user's request.
                managerStops.latestUserExit(packageName, exits, sinceMillis)
            }
            .getOrNull()
    }

    /** Enough to see past a memory kill and restart. */
    private const val EXIT_RECORDS = 5

    @Volatile private var userClose: Pair<String, Long>? = null

    fun takeUserClose(): Pair<String, Long>? = userClose.also { userClose = null }

    /** Kept until reopened; unlike [userClose] not taken, as both the hide and the restart consult it. */
    @Volatile private var closedApp: Pair<String, Long>? = null

    fun mayActFor(packageName: String): Boolean =
        openedAgainSinceClose(packageName, closedApp, HidingForeground.foregroundResumedAt)

    /**
     * A recents swipe may leave no pause, so a closed app can still be named in front; a live read ([resumedAt] null)
     * cannot.
     */
    internal fun openedAgainSinceClose(
        packageName: String,
        closed: Pair<String, Long>?,
        resumedAt: Long?,
    ): Boolean = closed == null || closed.first != packageName || resumedAt == null || resumedAt > closed.second

    /** Kept past the hide's end: the reset baseline would otherwise let the stale report hide everything again. */
    internal fun forgetCloseOnceReopened(foreground: String?) {
        val closed = closedApp ?: return
        if (
            foreground == closed.first &&
                openedAgainSinceClose(closed.first, closed, HidingForeground.foregroundResumedAt)
        ) {
            closedApp = null
        }
    }

    internal val managerStops = Hiding.ManagerStops()

    internal fun recordClose(packageName: String, sinceMillis: Long): Long? {
        val closedAt = userCloseSince(packageName, sinceMillis) ?: return null
        val close = packageName to closedAt
        closedApp = close
        userClose = close
        return closedAt
    }
}
