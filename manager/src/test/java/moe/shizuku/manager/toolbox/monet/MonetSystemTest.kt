package moe.shizuku.manager.toolbox.monet

import kotlin.time.Duration
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.utils.RecordingShell
import org.junit.Assert.assertEquals
import org.junit.Test

class MonetSystemTest {

    private val seed = requireNotNull(SeedColor.parse("B388FF"))
    private val preset = MonetSource.Preset(seed, ThemeStyle.VIBRANT)
    private val written = writeOverlayCommand(overlayJson(preset, appliedAtEpochSeconds = 42))

    private fun apply(shell: RecordingShell) = runBlocking {
        MonetSystem.apply(shell, preset, nowEpochSeconds = 42, pause = Duration.ZERO)
    }

    @Test
    fun `a write that reads back is applied, after one read`() {
        val shell = RecordingShell { if (it == READ_OVERLAY_COMMAND) overlayJson(preset, 42) else null }
        assertEquals(ApplyOutcome.Applied(OverlaySetting.Preset(seed, ThemeStyle.VIBRANT)), apply(shell))
        assertEquals(listOf(written, READ_OVERLAY_COMMAND), shell.commands)
    }

    @Test
    fun `a write that never reads back is not confirmed, after a bounded number of reads`() {
        val shell = RecordingShell { if (it == READ_OVERLAY_COMMAND) "null" else null }
        assertEquals(ApplyOutcome.NotConfirmed(OverlaySetting.Absent), apply(shell))
        assertEquals(1 + MonetSystem.READ_BACK_ATTEMPTS_MAX, shell.commands.size)
    }

    @Test
    fun `a write the shell refuses reads nothing back`() {
        val shell = RecordingShell(failing = setOf(written))
        assertEquals(ApplyOutcome.WriteFailed, apply(shell))
        assertEquals(listOf(written), shell.commands)
    }

    @Test
    fun `the platform's wallpaper colour is taken without asking MIUI`() {
        val shell = RecordingShell()
        assertEquals(
            WallpaperSeed.Found(seed, WallpaperSeedSource.SYSTEM),
            MonetSystem.wallpaperSeed(0xFFB388FF.toInt(), shell),
        )
        assertEquals(emptyList<String>(), shell.commands)
    }

    @Test
    fun `without the platform's, the MIUI wallpaper service's`() {
        val shell = RecordingShell {
            if (it == MIUI_WALLPAPER_COMMAND) "which=1, primaryColors=[WallpaperColors: ffb388ff]" else null
        }
        assertEquals(WallpaperSeed.Found(seed, WallpaperSeedSource.MIUI), MonetSystem.wallpaperSeed(null, shell))
    }

    @Test
    fun `neither is not found`() {
        assertEquals(WallpaperSeed.NotFound, MonetSystem.wallpaperSeed(null, RecordingShell()))
        assertEquals(WallpaperSeed.NotFound, MonetSystem.wallpaperSeed(null, RecordingShell { "no service" }))
    }
}
