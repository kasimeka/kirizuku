package moe.shizuku.manager.stop

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.foreground.ForegroundListeners
import moe.shizuku.manager.ext.foreground.ForegroundService
import moe.shizuku.manager.ext.settings.SettingWatchers
import moe.shizuku.manager.ext.settings.SettingsWatchService
import moe.shizuku.manager.ext.shortcuts.Shortcuts
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.worker.UpdateCheckWorker

internal fun BackgroundPart.mayRunNow(): Boolean = mayRun(ShizukuSettings.getStopMark())

/** The parts together: after a stop, and after the start that ends it. */
internal object Background {
    private val scope = guardedScope(Dispatchers.IO)

    /** A start was asked for after a stop. Android may refuse the services until the server is there. */
    private val isComingBack = AtomicBoolean(false)

    /** The user, or a server that is there all the same, ends the stop. */
    fun startWanted(context: Context) {
        if (ShizukuSettings.getStopMark() == NONE) return
        ShizukuSettings.setStopMark(NONE)
        isComingBack.set(true)
        val _ = scope.launch { settle(context) }
    }

    fun serverRuns(context: Context) {
        startWanted(context)
        if (isComingBack.getAndSet(false)) {
            val _ = scope.launch { settle(context) }
        }
    }

    /** Starts each part that is on and may run, and ends the others. Runs shell commands: not on main. */
    fun settle(context: Context) {
        // The unlock starts them.
        if (!context.isUserUnlockedCompat()) return
        if (ShizukuSettings.getWatchdog() && BackgroundPart.WATCHDOG.mayRunNow()) {
            val _ = WatchdogService.start(context)
            WatchdogAlarmReceiver.schedule(context)
        } else {
            WatchdogService.stop(context)
            WatchdogAlarmReceiver.cancel(context)
        }
        HidingWatchService.refresh(context)
        Shortcuts.refresh(context)
        ForegroundService.refresh(context)
        SettingsWatchService.refresh(context)
        AccessibilityKeepAliveService.refresh(context)
        RingerLockService.refresh(context)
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
                DEBUG_SWITCHES -> return emptyList()
                ACCESSIBILITY_LOCK ->
                    AccessibilityKeepAlive.wanted(context).isNotEmpty() to R.string.stop_part_accessibility_lock
                SOUND_LOCK -> RingerLock.hasWorkToDo() to R.string.sound_lock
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
