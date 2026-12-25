package moe.shizuku.manager.toolbox.monet

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.shizuku.manager.utils.Shell

internal sealed interface ApplyOutcome {
    data class Applied(val setting: OverlaySetting) : ApplyOutcome

    /** Written, yet every read-back showed something else, or nothing when [setting] is null. */
    data class NotConfirmed(val setting: OverlaySetting?) : ApplyOutcome

    data object WriteFailed : ApplyOutcome
}

internal enum class WallpaperSeedSource {
    SYSTEM,
    MIUI,
}

internal sealed interface WallpaperSeed {
    data class Found(val seed: SeedColor, val source: WallpaperSeedSource) : WallpaperSeed

    data object NotFound : WallpaperSeed
}

/** The overlay setting and the wallpaper's colour, through the shell user. Blocking; call off the main thread. */
internal object MonetSystem {

    /** `settings put` is synchronous, so the first read-back is normally the answer; the rest cover a slow provider. */
    const val READ_BACK_ATTEMPTS_MAX = 5

    private val ReadBackPause = 200.milliseconds

    /** Null when the shell could not answer. */
    fun read(shell: Shell): OverlaySetting? = shell.output(READ_OVERLAY_COMMAND)?.let(::parseOverlay)

    suspend fun apply(
        shell: Shell,
        source: MonetSource,
        nowEpochSeconds: Long,
        pause: Duration = ReadBackPause,
    ): ApplyOutcome {
        if (!shell.ok(writeOverlayCommand(overlayJson(source, nowEpochSeconds)))) return ApplyOutcome.WriteFailed
        var last: OverlaySetting? = null
        for (attempt in 0 until READ_BACK_ATTEMPTS_MAX) {
            if (attempt > 0) delay(pause)
            last = read(shell)
            if (last?.isFrom(source) == true) return ApplyOutcome.Applied(last)
        }
        return ApplyOutcome.NotConfirmed(last)
    }

    /** The platform's answer when it has one ([systemArgb]), else the MIUI wallpaper service's. */
    fun wallpaperSeed(systemArgb: Int?, shell: Shell): WallpaperSeed =
        systemArgb?.let { WallpaperSeed.Found(SeedColor.of(it), WallpaperSeedSource.SYSTEM) }
            ?: shell.output(MIUI_WALLPAPER_COMMAND)?.let(::miuiWallpaperSeed)?.let {
                WallpaperSeed.Found(it, WallpaperSeedSource.MIUI)
            }
            ?: WallpaperSeed.NotFound
}
