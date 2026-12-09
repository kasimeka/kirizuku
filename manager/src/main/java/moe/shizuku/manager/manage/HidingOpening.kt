package moe.shizuku.manager.manage

import android.content.Intent
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.utils.runShellCommand

/**
 * Hide, then open: the hold that keeps a listed app's signals hidden while it starts, and the restart that makes an app
 * already running read them again.
 */
object HidingOpening {

    private const val PREF_RESTART_ON_OPEN = "hiding_restart_on_open"

    /** Off by default: the force-stop loses the app's state. For apps that read the settings during startup. */
    fun isRestartOnOpenEnabled(): Boolean = ShizukuSettings.getPreferences().getBoolean(PREF_RESTART_ON_OPEN, false)

    fun setRestartOnOpen(enabled: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(PREF_RESTART_ON_OPEN, enabled) }
    }

    /**
     * Hides before the launch (YONO SBI crashed with the write a second after it, on a Nothing A065), and holds the
     * hide so the next pass does not restore it before the app is in front.
     */
    fun openWithHiding(signal: Signal, packageName: String): Boolean {
        val hidden = Hiding.hide(signal, packageName)

        val intent =
            ShizukuApplication.appContext.packageManager
                .getLaunchIntentForPackage(packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent == null) {
            forgetOpening()
            return hidden
        }

        openingRef.set(packageName to System.currentTimeMillis())
        runCatching { ShizukuApplication.appContext.startActivity(intent) }
            .onFailure {
                note(HidingWhat.OPEN_HIDDEN_FAILED, packageName, it)
                forgetOpening()
            }
        return hidden
    }

    fun isOpening(packageName: String): Boolean = openingPackage() == packageName

    /** The first half of a hide-then-open; the caller opens the app. */
    fun hideAllFor(packageName: String): Boolean {
        // One signal at a time: hiding one debugging switch changes whether the next carries the session.
        val hidden =
            Signal.entries
                .asSequence()
                .filter {
                    HidingLists.isSignalEnabled(it) &&
                        packageName in HidingLists.appsFor(it) &&
                        !Hiding.carriesSession(it)
                }
                .map { runCatching { Hiding.hide(it, packageName) }.getOrDefault(false) }
                .toList()
        openingRef.set(packageName to System.currentTimeMillis())
        return hidden.any { it }
    }

    /**
     * Hiding Shizuku's own transport kills the shell, so the shell only stops the app and opens [HidingLaunchActivity],
     * which, being in front, hides with this app's WRITE_SECURE_SETTINGS and reopens the app.
     */
    fun restartForLaunch(packageName: String): Boolean {
        if (!PACKAGE_NAME.matches(packageName)) {
            Log.event(HidingEvent(HidingWhat.RESTART_NOT_A_PACKAGE))
            return false
        }
        if (!Hiding.shellAvailable()) {
            note(HidingWhat.RESTART_NO_SHELL, packageName)
            return false
        }
        if (!launchable(packageName)) {
            note(HidingWhat.RESTART_NOTHING_TO_LAUNCH, packageName)
            return false
        }

        openingRef.set(packageName to System.currentTimeMillis())

        // So its exit record is not read as the user's close; taken before the call, never after the record.
        val stopAt = System.currentTimeMillis()
        HidingCloses.managerStops.record(packageName, stopAt)
        // Reopening a running app changes nothing. A stop that did not happen must not take the user's close.
        if (!PackageTools.forceStop(packageName)) {
            note(HidingWhat.RESTART_FORCE_STOP_FAILED, packageName)
            HidingCloses.managerStops.forget(packageName, stopAt)
            forgetOpening()
            return false
        }

        val self = ShizukuApplication.appContext.packageName
        val trampoline = "$self/${HidingLaunchActivity::class.java.name}"
        val output = runShellCommand("am start -n $trampoline --es ${HidingLaunchActivity.EXTRA_PACKAGE} $packageName")
        // The trampoline may cut the shell's transport before `am start` answers.
        val started = output == null || !output.contains("Error")

        if (!started) {
            note(HidingWhat.RESTART_DID_NOT_TAKE, packageName)
            forgetOpening()
        }
        return started
    }

    private fun note(what: HidingWhat, packageName: String, error: Throwable? = null) =
        Log.event(HidingEvent(what, app = PackageName(packageName), error = error?.let(ErrorClass::of)))

    private fun launchable(packageName: String): Boolean =
        runCatching { ShizukuApplication.appContext.packageManager.getLaunchIntentForPackage(packageName) != null }
            .getOrDefault(false)

    private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** Released only by compare-and-set, so a newer hold written meanwhile is never lost. */
    private val openingRef = AtomicReference<Pair<String, Long>?>(null)

    private const val OPENING_GRACE_MS = 15_000L

    private fun openingHold(): Pair<String, Long>? {
        while (true) {
            val hold = openingRef.get() ?: return null
            if (System.currentTimeMillis() - hold.second <= OPENING_GRACE_MS) return hold
            if (openingRef.compareAndSet(hold, null)) return null
        }
    }

    private fun releaseOpening(hold: Pair<String, Long>) {
        openingRef.compareAndSet(hold, null)
    }

    private fun openingPackage(): String? = openingHold()?.first

    /** Between the hide and the watch's next pass, the only record that a debugging toggle is held off. */
    fun pendingOpening(): String? = openingPackage()

    private fun forgetOpening() {
        openingRef.set(null)
    }

    /** [foregroundSince] null is a live read, which cannot be stale. */
    internal fun openingSeen(
        opening: String,
        openingAt: Long,
        foreground: String?,
        foregroundSince: Long?,
    ): Boolean = foreground == opening && (foregroundSince == null || foregroundSince >= openingAt)

    /** Dropped only when another app (not ours, not nothing) is in front, or the app is force-stopped every pass. */
    internal fun restartMarkerAfter(marker: String?, foreground: String?, self: String): String? =
        when (foreground) {
            null,
            marker,
            self -> marker
            else -> null
        }

    /** Released only by a report newer than the hold: right after a restart's force-stop the old top is still named. */
    internal fun settle(foreground: String?, foregroundSince: Long?): String? {
        openingHold()?.let { hold ->
            if (openingSeen(hold.first, hold.second, foreground, foregroundSince)) releaseOpening(hold)
        }
        return openingPackage()
    }
}
