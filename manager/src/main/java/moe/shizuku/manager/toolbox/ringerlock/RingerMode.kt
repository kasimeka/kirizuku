package moe.shizuku.manager.toolbox.ringerlock

import android.media.AudioManager
import androidx.annotation.StringRes
import moe.shizuku.manager.R

/** [platform] is `AudioManager`'s number for it, and its name is what `cmd audio set-ringer-mode` takes. */
enum class RingerMode(val platform: Int, @param:StringRes val labelRes: Int) {
    NORMAL(AudioManager.RINGER_MODE_NORMAL, R.string.ringer_lock_mode_normal),
    VIBRATE(AudioManager.RINGER_MODE_VIBRATE, R.string.vibrate),
    SILENT(AudioManager.RINGER_MODE_SILENT, R.string.ringer_lock_mode_silent);

    companion object {
        fun of(platform: Int): RingerMode? = entries.firstOrNull { it.platform == platform }
    }
}
