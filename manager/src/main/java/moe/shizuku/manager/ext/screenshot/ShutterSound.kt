package moe.shizuku.manager.ext.screenshot

import android.content.Context
import android.media.AudioManager
import android.media.MediaActionSound

internal object ShutterSound {
    private val sounds by lazy(::MediaActionSound)

    /** [MediaActionSound] plays whatever the ringer is set to, so this looks first. */
    fun play(context: Context) {
        if (context.getSystemService(AudioManager::class.java)?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        sounds.play(MediaActionSound.SHUTTER_CLICK)
    }
}
