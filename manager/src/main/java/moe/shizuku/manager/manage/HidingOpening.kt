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
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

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
     * hide so the next pass does not restore it before the app is in front. This user's copy only: it is opened with
     * this app's own launch intent.
     */
    fun openWithHiding(signal: Signal, packageName: String): Boolean {
        val app = UserPackage.own(packageName)
        val hidden = Hiding.hide(signal, app)

        val intent =
            ShizukuApplication.appContext.packageManager
                .getLaunchIntentForPackage(packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent == null) {
            forgetOpening()
            return hidden
        }

        // Where nothing may be hidden there is nothing to hold, and a hold keeps a start waiting.
        if (BackgroundPart.HIDING_WATCH.mayRunNow()) openingRef.set(app to System.currentTimeMillis())
        runCatching { ShizukuApplication.appContext.startActivity(intent) }
            .onFailure {
                note(OPEN_HIDDEN_FAILED, app, it)
                forgetOpening()
            }
        return hidden
    }

    fun isOpening(app: UserPackage): Boolean = openingPackage() == app

    /** The first half of a hide-then-open; the caller opens the app. */
    fun hideAllFor(app: UserPackage): Boolean {
        // Nothing would put it back.
        if (!BackgroundPart.HIDING_WATCH.mayRunNow()) return false
        // One signal at a time: hiding one debugging switch changes whether the next carries the session.
        val hidden =
            Signal.entries
                .asSequence()
                .filter { app in HidingLists.appsFor(it) && !Hiding.carriesSession(it) }
                .map { runCatching { Hiding.hide(it, app) }.getOrDefault(false) }
                .toList()
        openingRef.set(app to System.currentTimeMillis())
        return hidden.any { it }
    }

    /**
     * Hiding Shizuku's own transport kills the shell, so the shell only stops the app and opens [HidingLaunchActivity],
     * which, being in front, hides with this app's WRITE_SECURE_SETTINGS and reopens the app.
     */
    fun restartForLaunch(app: UserPackage, shell: Shell = ShizukuShell): Boolean {
        if (!PACKAGE_NAME.matches(app.packageName)) {
            Log.event(HidingEvent(RESTART_NOT_A_PACKAGE))
            return false
        }
        if (!Hiding.shellAvailable()) {
            note(RESTART_NO_SHELL, app)
            return false
        }
        if (!HidingLaunchActivity.launchable(ShizukuApplication.appContext, app)) {
            note(RESTART_NOTHING_TO_LAUNCH, app)
            return false
        }

        openingRef.set(app to System.currentTimeMillis())

        // So its exit record is not read as the user's close; taken before the call, never after the record.
        val stopAt = System.currentTimeMillis()
        HidingCloses.managerStops.record(app, stopAt)
        // Reopening a running app changes nothing. A stop that did not happen must not take the user's close.
        if (!PackageTools.forceStop(app, shell)) {
            note(RESTART_FORCE_STOP_FAILED, app)
            HidingCloses.managerStops.forget(app, stopAt)
            forgetOpening()
            return false
        }

        val self = ShizukuApplication.appContext.packageName
        val trampoline = "$self/${HidingLaunchActivity::class.java.name}"
        val output =
            shell.output(
                "am start -n $trampoline --es ${HidingLaunchActivity.EXTRA_PACKAGE} ${app.packageName}" +
                    " --ei ${HidingLaunchActivity.EXTRA_USER} ${app.user.value}"
            )
        // The trampoline may cut the shell's transport before `am start` answers.
        val started = output == null || !output.contains("Error")

        if (!started) {
            note(RESTART_DID_NOT_TAKE, app)
            forgetOpening()
        }
        return started
    }

    private fun note(what: HidingWhat, app: UserPackage, error: Throwable? = null) =
        Log.event(HidingEvent(what, app = PackageName(app.packageName), error = error?.let(ErrorClass::of)))

    private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** Released only by compare-and-set, so a newer hold written meanwhile is never lost. */
    private val openingRef = AtomicReference<Pair<UserPackage, Long>?>(null)

    private const val OPENING_GRACE_MS = 15_000L

    private fun openingHold(): Pair<UserPackage, Long>? {
        while (true) {
            val hold = openingRef.get() ?: return null
            if (System.currentTimeMillis() - hold.second <= OPENING_GRACE_MS) return hold
            if (openingRef.compareAndSet(hold, null)) return null
        }
    }

    private fun releaseOpening(hold: Pair<UserPackage, Long>) {
        openingRef.compareAndSet(hold, null)
    }

    private fun openingPackage(): UserPackage? = openingHold()?.first

    /** Between the hide and the watch's next pass, the only record that a debugging toggle is held off. */
    fun pendingOpening(): UserPackage? = openingPackage()

    /** How long the hold of an opening still lasts without a sign of the app; null when none is held. */
    fun pendingOpeningLeftMs(): Long? =
        openingHold()?.let { (_, sinceMs) ->
            (sinceMs + OPENING_GRACE_MS + 1 - System.currentTimeMillis()).coerceAtLeast(1)
        }

    private fun forgetOpening() {
        openingRef.set(null)
    }

    /**
     * [foregroundSince] null is a live read, which cannot be stale. Any copy of the package counts: the activity hook
     * names no user, so the hold may be for a guessed copy, and the copy that came up is the answer.
     */
    internal fun openingSeen(
        opening: UserPackage,
        openingAt: Long,
        foreground: UserPackage?,
        foregroundSince: Long?,
    ): Boolean =
        foreground?.packageName == opening.packageName && (foregroundSince == null || foregroundSince >= openingAt)

    /** Dropped only when another app (not ours, not nothing) is in front, or the app is force-stopped every pass. */
    internal fun restartMarkerAfter(marker: UserPackage?, foreground: UserPackage?, self: UserPackage): UserPackage? =
        when (foreground) {
            null,
            marker,
            self -> marker
            else -> null
        }

    /** Released only by a report newer than the hold: right after a restart's force-stop the old top is still named. */
    internal fun settle(foreground: UserPackage?, foregroundSince: Long?): UserPackage? {
        openingHold()?.let { hold ->
            if (openingSeen(hold.first, hold.second, foreground, foregroundSince)) releaseOpening(hold)
        }
        return openingPackage()
    }
}
