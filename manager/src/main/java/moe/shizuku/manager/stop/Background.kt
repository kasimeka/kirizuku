package moe.shizuku.manager.stop

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.accesslog.AccessLogService
import moe.shizuku.manager.accesslog.AccessLoggers
import moe.shizuku.manager.ext.foreground.ForegroundListeners
import moe.shizuku.manager.ext.foreground.ForegroundService
import moe.shizuku.manager.ext.settings.SettingWatchers
import moe.shizuku.manager.ext.settings.SettingsWatchService
import moe.shizuku.manager.ext.shortcuts.ShortcutService
import moe.shizuku.manager.ext.shortcuts.Shortcuts
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.lockdown.LockdownService
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.callOffStarts
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
import moe.shizuku.manager.trial.TrialService
import moe.shizuku.manager.trial.Trials
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.worker.UpdateCheckWorker
import rikka.shizuku.server.LastStop

internal fun BackgroundPart.mayRunNow(): Boolean = mayRun(ShizukuSettings.getStopMark())

/** The parts together: after a stop, and after the start that ends it. */
internal object Background {
    private val scope = guardedScope(Dispatchers.IO)

    val comeback = Comeback(endStop = { ShizukuSettings.changeStopMark { NONE } != NONE })

    fun startWanted(context: Context) = settleIf(comeback.onStartWanted(), context)

    fun serverRuns(context: Context) {
        // What it says of a start that failed is over, whoever started this one.
        context.notificationManager.cancel(AdbStartRun.NOTIFICATION_ID)
        settleIf(comeback.onServerRuns(), context)
    }

    /**
     * Somebody stopped Shizuku in the kirizuku of another user: here too, nothing starts it again. Blocking: the server
     * goes once this returns, and what hiding changed may need it to go back.
     */
    fun stoppedElsewhere(context: Context, isUntilStart: Boolean) {
        val _ = ShizukuSettings.changeStopMark { it.stoppedElsewhere(isUntilStart) }
        ShizukuSettings.noteStopSeen(LastStop.read())
        ShizukuStateMachine.tell(StoppedElsewhere)
        callOffStarts(context, STOPPED_BY_USER)
        val _ = HidingWatchService.endAndRestore(context)
        settleIf(isDue = true, context)
    }

    private fun settleIf(isDue: Boolean, context: Context) {
        if (isDue) {
            val _ = scope.launch { settle(context) }
        }
    }

    /** Starts each part that is on and may run, and ends the others. Runs shell commands: not on main. */
    @Synchronized
    fun settle(context: Context) {
        if (!BackgroundPart.WATCHDOG.mayRunNow()) WatchdogAlarmReceiver.cancel(context)
        // The unlock starts them.
        if (!context.isUserUnlockedCompat()) return
        if (ShizukuSettings.getWatchdog() && BackgroundPart.WATCHDOG.mayRunNow()) {
            val _ = WatchdogService.start(context)
            WatchdogAlarmReceiver.schedule(context)
        } else {
            WatchdogService.stop(context)
            WatchdogAlarmReceiver.cancel(context)
        }
        if (!BackgroundPart.WATCHDOG.mayRunNow()) WatchdogService.withdrawNotices(context)
        HidingWatchService.refresh(context)
        ShortcutService.refresh(context)
        // Here and not later: once the server is gone the phone's own delay cannot be put back.
        val _ = Shortcuts.syncSystemActions(context)
        ForegroundService.refresh(context)
        SettingsWatchService.refresh(context)
        AccessLogService.refresh(context)
        TrialService.refresh(context)
        AccessibilityKeepAliveService.refresh(context)
        RingerLockService.refresh(context)
        LockdownService.refresh(context)
        UpdateCheckWorker.schedule(context)
    }

    /** The names of what [mark] would end now, as the user knows them. */
    fun endedBy(mark: StopMark, context: Context): List<String> =
        BackgroundPart.entries
            .filter { it.mayRunNow() && !it.mayRun(mark) }
            .flatMap { names(it, context) }
            .map(context::getString)

    private fun names(part: BackgroundPart, context: Context): List<Int> {
        val (isOn, name) =
            when (part) {
                WATCHDOG -> ShizukuSettings.getWatchdog() to R.string.watchdog
                HIDING_WATCH -> return hidingNames()
                SHORTCUTS -> Shortcuts.active(context).isNotEmpty() to R.string.capability_shortcuts
                APP_WATCH -> ForegroundListeners.active(context).isNotEmpty() to R.string.stop_part_app_watch
                SETTINGS_WATCH -> SettingWatchers.active(context).isNotEmpty() to R.string.stop_part_settings_watch
                ACCESS_LOG -> AccessLoggers.active(context).isNotEmpty() to R.string.access_log_title
                TRIAL -> Trials.isOn() to R.string.trial_channel
                DEBUG_SWITCHES,
                START -> return emptyList()
                ACCESSIBILITY_LOCK ->
                    AccessibilityKeepAlive.wanted(context).isNotEmpty() to R.string.stop_part_accessibility_lock
                SOUND_LOCK -> RingerLock.hasWorkToDo() to R.string.sound_lock
                LOCKDOWN -> Lockdowns.isOn() to R.string.lockdown_channel
                UPDATE_CHECK -> UpdateHelper.isCheckForUpdatesEnabled() to R.string.check_for_updates
            }
        return if (isOn) listOf(name) else emptyList()
    }

    private fun hidingNames(): List<Int> = buildList {
        if (HidingLists.isActive()) add(R.string.hiding)
        if (HidingWatchService.rotationHasWork()) add(R.string.stop_part_rotation)
        if (HidingWatchService.holds().any { it.hasWork() }) add(R.string.tab_force_dark)
    }
}
