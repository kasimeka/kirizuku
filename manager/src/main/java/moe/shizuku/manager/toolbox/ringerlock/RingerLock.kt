package moe.shizuku.manager.toolbox.ringerlock

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.RingerLockEvent
import moe.shizuku.manager.utils.newShellProcess
import rikka.shizuku.Shizuku

/**
 * Keeps the ringer mode at the value it had before the device locked.
 *
 * The mode is changed through the shell, not by this app. `cmd audio set-ringer-mode` is the audio service's own
 * command, so it works where a background app cannot change the ringer on Android 17, and the shell holds the
 * `MANAGE_AUDIO_POLICY` permission the command asks for. The command arrived with Android 15, which is why the feature
 * is offered only from there.
 *
 * Nothing here can stop the first change: the platform gives an app no way to intercept a quick settings tile or a
 * volume key. The watch puts the mode back as soon as it sees a different one, which is the "block or immediately
 * revert" the feature request asks for.
 */
object RingerLock {

    /** `cmd audio set-ringer-mode` exists from Android 15. */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    fun isEnabled(): Boolean = ShizukuSettings.getRingerLock()

    fun hasWorkToDo(): Boolean = isSupported() && isEnabled()

    fun setEnabled(context: Context, enabled: Boolean) {
        ShizukuSettings.setRingerLock(enabled)
        if (!enabled) ShizukuSettings.setRingerLockMode(null)
        RingerLockService.refresh(context)
    }

    fun currentMode(context: Context): RingerMode? =
        context.getSystemService(AudioManager::class.java)?.ringerMode?.let(RingerMode::of)

    /** Whether the keyguard is up, which is when the mode is held. */
    fun locked(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    /**
     * Puts the ringer back in [mode] through the shell, answering whether the command exited 0.
     *
     * Called off the main thread: the shell call blocks until the command is done.
     */
    fun setMode(mode: RingerMode): Boolean {
        if (!Shizuku.pingBinder()) return false

        val process = newShellProcess("cmd audio set-ringer-mode ${mode.name}") ?: return false
        return try {
            process.waitFor() == 0
        } catch (e: InterruptedException) {
            Log.event(RingerLockEvent(SET_FAILED, error = ErrorClass.of(e)))
            false
        } finally {
            val _ = runCatching { process.destroy() }
        }
    }
}
