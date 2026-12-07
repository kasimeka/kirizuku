package moe.shizuku.manager.manage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.utils.runShellCommand

/** Which app is in front, asked of the usage events where the platform will answer and of the shell where not. */
object HidingForeground {

    fun hasUsageAccess(): Boolean =
        runCatching {
                val appOps = ShizukuApplication.application.getSystemService(AppOpsManager::class.java) ?: return false
                val mode =
                    appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        ShizukuApplication.application.packageName,
                    )
                mode == AppOpsManager.MODE_ALLOWED
            }
            .getOrDefault(false)

    /**
     * Usage events keep answering while hiding the transport has killed the shell. Folded incrementally: an app can sit
     * in front longer than any query window. The shell is the fallback without usage access.
     */
    fun foregroundPackage(): String? = if (hasUsageAccess()) foregroundFromUsage() else foregroundFromShell()

    /** By activity: switching screens can record the old activity's pause after the new one's resume. */
    internal data class TopActivity(
        val packageName: String,
        val className: String?,
        /** 0 when unknown; tells a stale top apart, see [openingSeen]. */
        val resumedAt: Long = 0L,
    )

    /** Only the top activity's own pause clears it; without class names, packages are compared. */
    internal fun foldForegroundEvent(
        top: TopActivity?,
        eventType: Int,
        packageName: String?,
        className: String?,
        timeStamp: Long = 0L,
    ): TopActivity? {
        if (packageName == null) return top
        return when (eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> TopActivity(packageName, className, timeStamp)
            UsageEvents.Event.ACTIVITY_PAUSED ->
                when {
                    top == null || top.packageName != packageName -> top
                    top.className == null || className == null -> null
                    top.className == className -> null
                    else -> top
                }

            else -> top
        }
    }

    /** Events can become readable after their timestamp, so the last [EVENT_SETTLE_MILLIS] are re-read every pass. */
    private var settledUntil = 0L

    private var settledTop: TopActivity? = null

    private var cachedForeground: String? = null

    /** Null for a live read (the shell, or nothing in front). */
    @Volatile
    internal var foregroundResumedAt: Long? = null
        private set

    private const val EVENT_SETTLE_MILLIS = 5_000L

    private fun foregroundFromUsage(): String? {
        val manager =
            ShizukuApplication.application.getSystemService(UsageStatsManager::class.java) ?: return cachedForeground

        val now = System.currentTimeMillis()
        val since = if (settledUntil == 0L) now - FIRST_LOOK_BACK_MILLIS else settledUntil
        val events = runCatching { manager.queryEvents(since, now) }.getOrNull() ?: return cachedForeground

        val settleBefore = now - EVENT_SETTLE_MILLIS
        val event = UsageEvents.Event()
        var top = settledTop
        var settled = settledTop
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            top =
                foldForegroundEvent(
                    top,
                    event.eventType,
                    event.packageName,
                    event.className,
                    event.timeStamp,
                )
            if (event.timeStamp < settleBefore) settled = top
        }

        settledUntil = maxOf(since, settleBefore)
        settledTop = settled
        cachedForeground = top?.packageName
        foregroundResumedAt = top?.resumedAt?.takeIf { it > 0L }
        return cachedForeground
    }

    /** Filtered on the device: ~20 ms. */
    private fun foregroundFromShell(): String? {
        foregroundResumedAt = null
        val line =
            runShellCommand(
                "dumpsys activity activities 2>/dev/null | " + "grep -m1 -E 'topResumedActivity|mResumedActivity'"
            ) ?: return null

        // topResumedActivity=ActivityRecord{91967062 u0 com.example/.MainActivity t429}
        return FOREGROUND.find(line)?.groupValues?.get(1)
    }

    private const val FIRST_LOOK_BACK_MILLIS = 10 * 60 * 1000L

    private val FOREGROUND = Regex("""\bu\d+\s+([A-Za-z0-9_.]+)/""")
}
