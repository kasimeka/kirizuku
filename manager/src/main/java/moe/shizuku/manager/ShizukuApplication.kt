package moe.shizuku.manager

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.lockdown.LockdownGate
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.Crash
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.receiver.UserUnlockedStarter
import moe.shizuku.manager.receiver.WatchdogAlarmReceiver
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.storage.AndroidFiles
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.utils.HiddenApiExemption
import moe.shizuku.manager.widget.followSwitches
import moe.shizuku.manager.worker.UpdateCheckWorker

class ShizukuApplication : Application() {

    companion object {

        init {
            val _ = HiddenApiExemption.ensureExempted()
            System.loadLibrary("adb")
        }

        lateinit var application: ShizukuApplication
            private set

        lateinit var appContext: Context
            private set

        /** Less than the server waits for an answer. */
        private const val CREATED_MS_MAX = 2000L

        /**
         * For a provider's call, off the main thread: Android starts a process for one and lets it through before the
         * application is created, which opens the settings and ends a stop from before a reboot. What is posted to the
         * main thread comes after both.
         */
        fun awaitCreated() {
            val created = CountDownLatch(1)
            val _ = Handler(Looper.getMainLooper()).post(created::countDown)
            val _ = created.await(CREATED_MS_MAX, TimeUnit.MILLISECONDS)
        }
    }

    private fun init(context: Context) {
        ShizukuSettings.initialize(context)
        RootGrants.follow()
        followSwitches(context)
        if (BuildConfig.TOOLBOX_ENABLED) ExtensionHost.initBuiltIns(context)
        // The first record of the boot's timeline: its uptime and lock state say how late everything after it is.
        Log.event(AppEvent(PROCESS_STARTED))
        // A reboot starts the server's run over: with start on boot off it is down on purpose,
        // and the watchdog must not read that as a crash. The app is started at boot by
        // WorkManager even when the boot receiver is disabled, so this is where it is noticed.
        ShizukuSettings.noteBootIfNeeded(context)
        ShizukuSettings.noteStopWhileAway()
        // The starter writes its own log into this app's external directories, and they are only
        // created on first use: create both now, so the paths exist before anything tries to
        // write to them. The media directory matters most, since that is the one another
        // process is allowed to write.
        val _ = runCatching { AndroidFiles(this).root(Area.EXTERNAL).mkdirs() }
        val _ = runCatching { getExternalMediaDirs()?.firstOrNull()?.mkdirs() }
        // The preference is the source of truth, so re-apply it to the boot receiver here: the
        // component can be left disabled with start on boot switched on.
        ShizukuSettings.updateBootReceiver(context)

        // Not before the first unlock: the watchdog is not direct-boot aware, so a process that woke
        // earlier cannot see the service (the platform answers "not found"). UserUnlockedStarter
        // starts it at the unlock instead.
        if (ShizukuSettings.getWatchdog() && context.isUserUnlockedCompat()) WatchdogService.start(context)
        // A process that woke before the first unlock has no WorkManager to start with, so the
        // boot start is made at the unlock and not left for BOOT_COMPLETED to find.
        UserUnlockedStarter.registerIfLocked(context)
        // Re-armed on every startup as well as at boot, because an update replaces the app and
        // takes its alarms with it: without this a phone that updates while the watchdog is on
        // would lose the backstop until its next reboot, which is exactly the kind of window the
        // backstop exists to close. Safe to call when the watchdog is off - it checks.
        WatchdogAlarmReceiver.schedule(context)

        // The background update check looks for a release and offers it in a notification.
        // WorkManager needs the unlock, so a process that woke earlier leaves it to the next
        // ordinary start; the periodic request itself survives if it was scheduled already.
        if (context.isUserUnlockedCompat()) UpdateCheckWorker.schedule(context)

        // Hiding and force dark are both rules about the app in front, and the same watch holds
        // both. A process that died while either was armed starts it again rather than leaving the
        // device with nothing holding what it set: a setting left hidden, or the force-dark
        // switches left on for a phone that is not showing the app they were meant for. Off the
        // main thread, because it asks the shell, and the platform may refuse a foreground service
        // started from the background - which is what the start it does is for. A process woken
        // before the first unlock cannot start it yet; UserUnlockedStarter does it at the unlock.
        HidingWatchService.startIfArmed(context, PROCESS_START)
        // The same process start, unlock and boot paths that bring the hiding watch back bring the slices' back too.
        ExtensionHost.startAll(context, PROCESS_START)
    }

    /**
     * Writes an uncaught exception into the app's own log before the process dies.
     *
     * A crash otherwise reaches only logcat, which a TV without a computer attached cannot read - and a crash in this
     * process is also what makes Android switch the pairing accessibility service back off the moment it is turned on,
     * with nothing on screen to say why. The first frames go into the record, because the class alone rarely says where
     * it was. The platform's own handler still runs afterwards, so the crash is reported as before.
     */
    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val _ = runCatching {
                val causes = generateSequence(error.cause) { it.cause }.take(Crash.MAX_CAUSES)
                Log.event(
                    Crash(
                        thread = thread.name,
                        error = ErrorClass.of(error),
                        causes = causes.map(ErrorClass::of).toList(),
                        frames =
                            error.stackTrace.take(Crash.MAX_FRAMES).map {
                                "${it.className}.${it.methodName}:${it.lineNumber}"
                            },
                    )
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        application = this
        appContext = applicationContext
        Log.init(this)
        recordCrashes()
        init(this)
        registerActivityLifecycleCallbacks(LockdownGate)
    }
}
