package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.BootEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.start.reapplyAdbWithoutDeveloperOptionsIfEnabled
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.guardedScope

class BootCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val onBoot =
            when (intent.action) {
                Intent.ACTION_LOCKED_BOOT_COMPLETED -> ::onLockedBoot
                Intent.ACTION_BOOT_COMPLETED -> ::onBootCompleted
                else -> return
            }
        val pending = goAsync()
        bootScope.launch {
            try {
                putBackThenStart({ reapplyAdbWithoutDeveloperOptionsIfEnabled(context) }) { onBoot(context) }
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * The first signal of a boot, delivered before the user has unlocked.
     *
     * A start that [canStartBeforeUnlock] is begun here, in [LockedBootStartService]: it needs nothing that waits for
     * the unlock, and goes through no WorkManager, whose database does. Any other waits for the unlock, which
     * [UserUnlockedStarter] is registered for. The start is asked for through [ShizukuReceiverStarter] like any other,
     * so that it is one start at a time and shows up in the log as a request with a reason.
     *
     * The watchdog is not started here: it is not direct-boot aware, so the platform cannot find it before the unlock.
     * [UserUnlockedStarter] starts it then, and the alarm backstop below is the one thing of the watchdog's that can be
     * armed now.
     */
    private fun onLockedBoot(context: Context) {
        Log.event(BootEvent(LOCKED_BOOT_COMPLETED))
        NetworkHold.tellAtBoot(context)

        val startOnBoot = ShizukuSettings.startsOnBoot()
        when (
            decideStartNow(
                userUnlocked = context.isUserUnlockedCompat(),
                startWanted = startOnBoot,
                manuallyStopped = !BackgroundPart.START.mayRunNow(),
                canStartLocked =
                    canStartBeforeUnlock(
                        ShizukuSettings.getStartMethod(),
                        // A TCP port left open across the reboot is all a USB start needs.
                        tcpPortOpen = EnvironmentUtils.getAdbTcpPort() > 0,
                    ),
            )
        ) {
            START_LOCKED -> ShizukuReceiverStarter.start(context, trigger = LOCKED_BOOT)

            SKIP_STOPPED -> Log.event(BootEvent(LOCKED_START_SKIPPED_STOPPED))

            SKIP_NOT_WANTED -> Log.event(BootEvent(LOCKED_START_SKIPPED_NOT_WANTED))

            // The method needs the unlock (or the user unlocked already, and BOOT_COMPLETED is
            // about to ask): nothing to do here.
            DEFER_UNTIL_UNLOCK,
            START -> Unit
        }

        WatchdogAlarmReceiver.schedule(context)
    }

    private fun onBootCompleted(context: Context) {
        Log.event(BootEvent(BOOT_COMPLETED))

        NetworkHold.tellAtBoot(context)

        // The receiver is enabled by either start on boot or ADB without Developer options,
        // so its presence says nothing about this setting; ask the setting itself.
        if (ShizukuSettings.startsOnBoot()) {
            // Android 15 and later send this to an app opened after a force-stop as well, so it is no proof of a boot:
            // a real one has ended a stop by now (noteBootIfNeeded).
            if (BackgroundPart.START.mayRunNow()) ShizukuReceiverStarter.start(context, trigger = BOOT)
            else Log.event(BootEvent(START_SKIPPED_STOPPED))
        }
        if (ShizukuSettings.getWatchdog()) WatchdogService.start(context)
        if (BuildConfig.TOOLBOX_ENABLED) ExtensionHost.initBuiltIns(context)
        // A backstop for the unlock hook: a process woken before the unlock may have missed it.
        // Starting a watch that is already running only delivers it another start command.
        HidingWatchService.startIfArmed(context, BOOT_COMPLETED)
        ExtensionHost.startAll(context, BOOT_COMPLETED)
        // Alarms do not survive a reboot, so the watchdog's backstop has to be armed again here
        // or the first process death after a restart is the one nothing comes back from. The
        // call checks the setting itself, so it is safe to make either way.
        WatchdogAlarmReceiver.schedule(context)
    }
}

private val bootScope = guardedScope(Dispatchers.Main.immediate)

/**
 * A reboot clears the ADB toggles, which a start needs first. [putBack] is off the main thread, where a write may go
 * through the server or root, and needs no unlock: it writes to the system, not to this app's storage.
 */
internal suspend fun putBackThenStart(putBack: () -> Unit, start: () -> Unit) {
    withContext(Dispatchers.IO) { putBack() }
    start()
}
