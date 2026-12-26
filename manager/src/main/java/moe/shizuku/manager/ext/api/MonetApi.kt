package moe.shizuku.manager.ext.api

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.toDynamicScheme
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.DynamicScheme
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.monet.ApplyOutcome
import moe.shizuku.manager.toolbox.monet.MonetSource
import moe.shizuku.manager.toolbox.monet.MonetSystem
import moe.shizuku.manager.toolbox.monet.OverlaySetting
import moe.shizuku.manager.toolbox.monet.SeedColor
import moe.shizuku.manager.toolbox.monet.ThemeStyle
import moe.shizuku.manager.toolbox.monet.WallpaperSeed
import moe.shizuku.manager.utils.ShizukuShell

private val PALETTE_TONES = listOf(0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100)

/** The system's Material You colours. */
internal fun monetApi(app: Context): ApiNamespace =
    apiNamespace("monet") {
        on("theme") {
            val setting = if (isShizukuRunning()) MonetSystem.read(ShizukuShell) else null
            val nightMode = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            themeRecord(setting, dark = nightMode == Configuration.UI_MODE_NIGHT_YES)
        }
        on("styles") {
            val seed = args.seed()
            val dark = args.flagOrNull("dark") == true
            ThemeStyle.entries.lua { style ->
                val scheme =
                    Color(seed.argb)
                        .toDynamicScheme(
                            isDark = dark,
                            style = style.toPaletteStyle(),
                            specVersion = ColorSpec.SpecVersion.SPEC_2021,
                        )
                record(
                    "style" to style.platformName.lua(),
                    "label" to app.getString(style.labelResId()).lua(),
                    "roles" to roles(scheme),
                    "palettes" to palettes(scheme),
                )
            }
        }
        on("wallpaper_seed") {
            val manager = app.getSystemService(WallpaperManager::class.java)
            val systemArgb =
                runCatching { manager?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }
                    .getOrNull()
            when (val found = MonetSystem.wallpaperSeed(systemArgb, ShizukuShell)) {
                is WallpaperSeed.Found ->
                    record(
                        "hex" to found.seed.hex.lua(),
                        "argb" to found.seed.argb.lua(),
                        "source" to found.source.name.lowercase().lua(),
                    )
                WallpaperSeed.NotFound -> refuse(ApiErrorCode.NOT_FOUND, "the wallpaper has no colour to tell")
            }
        }
        on("apply_preset") {
            applySource(MonetSource.Preset(args.seed(), args.choice("style", ThemeStyle.entries) { it.platformName }))
        }
        on("apply_wallpaper") { applySource(MonetSource.Wallpaper) }
    }

private fun ApiArgs.seed(): SeedColor =
    SeedColor.parse(text("hex")) ?: refuse(ApiErrorCode.INVALID, "'hex' must be a colour as RRGGBB")

private fun themeRecord(setting: OverlaySetting?, dark: Boolean): LuaValue {
    fun theme(source: String, vararg fields: Pair<String, LuaValue?>) =
        record("dark" to dark.lua(), "source" to source.lua(), *fields)
    return when (setting) {
        null -> theme("unavailable")
        OverlaySetting.Absent -> theme("absent")
        is OverlaySetting.Preset ->
            theme("preset", "hex" to setting.seed.hex.lua(), "style" to setting.style?.platformName?.lua())
        is OverlaySetting.HomeWallpaper -> theme("wallpaper", "style" to setting.style?.platformName?.lua())
        is OverlaySetting.Unreadable -> theme("unreadable", "raw" to setting.raw.lua())
    }
}

private fun applySource(source: MonetSource): LuaValue {
    requireShizuku()
    val nowSeconds = System.currentTimeMillis() / 1000L
    return when (runBlocking { MonetSystem.apply(ShizukuShell, source, nowSeconds) }) {
        is ApplyOutcome.Applied -> record("confirmed" to true.lua())
        is ApplyOutcome.NotConfirmed -> record("confirmed" to false.lua())
        ApplyOutcome.WriteFailed -> refuse(ApiErrorCode.FAILED, "the colours could not be written")
    }
}

private fun roles(scheme: DynamicScheme): LuaValue =
    record(
        "primary" to scheme.primary.lua(),
        "on_primary" to scheme.onPrimary.lua(),
        "primary_container" to scheme.primaryContainer.lua(),
        "on_primary_container" to scheme.onPrimaryContainer.lua(),
        "secondary" to scheme.secondary.lua(),
        "on_secondary" to scheme.onSecondary.lua(),
        "secondary_container" to scheme.secondaryContainer.lua(),
        "on_secondary_container" to scheme.onSecondaryContainer.lua(),
        "tertiary" to scheme.tertiary.lua(),
        "on_tertiary" to scheme.onTertiary.lua(),
        "tertiary_container" to scheme.tertiaryContainer.lua(),
        "on_tertiary_container" to scheme.onTertiaryContainer.lua(),
        "error" to scheme.error.lua(),
        "on_error" to scheme.onError.lua(),
        "error_container" to scheme.errorContainer.lua(),
        "on_error_container" to scheme.onErrorContainer.lua(),
        "background" to scheme.background.lua(),
        "on_background" to scheme.onBackground.lua(),
        "surface" to scheme.surface.lua(),
        "on_surface" to scheme.onSurface.lua(),
        "surface_variant" to scheme.surfaceVariant.lua(),
        "on_surface_variant" to scheme.onSurfaceVariant.lua(),
        "surface_dim" to scheme.surfaceDim.lua(),
        "surface_bright" to scheme.surfaceBright.lua(),
        "surface_container_lowest" to scheme.surfaceContainerLowest.lua(),
        "surface_container_low" to scheme.surfaceContainerLow.lua(),
        "surface_container" to scheme.surfaceContainer.lua(),
        "surface_container_high" to scheme.surfaceContainerHigh.lua(),
        "surface_container_highest" to scheme.surfaceContainerHighest.lua(),
        "outline" to scheme.outline.lua(),
        "outline_variant" to scheme.outlineVariant.lua(),
        "inverse_surface" to scheme.inverseSurface.lua(),
        "inverse_on_surface" to scheme.inverseOnSurface.lua(),
        "inverse_primary" to scheme.inversePrimary.lua(),
        "scrim" to scheme.scrim.lua(),
        "shadow" to scheme.shadow.lua(),
    )

private fun palettes(scheme: DynamicScheme): LuaValue =
    record(
        "primary" to scheme.primaryPalette.tones(),
        "secondary" to scheme.secondaryPalette.tones(),
        "tertiary" to scheme.tertiaryPalette.tones(),
        "error" to scheme.errorPalette.tones(),
        "neutral" to scheme.neutralPalette.tones(),
        "neutral_variant" to scheme.neutralVariantPalette.tones(),
    )

private fun TonalPalette.tones(): LuaValue =
    LuaValue.MapVal(PALETTE_TONES.associate { tone -> tone.toString() to tone(tone).lua() })

private fun ThemeStyle.toPaletteStyle(): PaletteStyle =
    when (this) {
        ThemeStyle.TONAL_SPOT -> PaletteStyle.TonalSpot
        ThemeStyle.VIBRANT -> PaletteStyle.Vibrant
        ThemeStyle.EXPRESSIVE -> PaletteStyle.Expressive
        ThemeStyle.SPRITZ -> PaletteStyle.Neutral
        ThemeStyle.RAINBOW -> PaletteStyle.Rainbow
        ThemeStyle.FRUIT_SALAD -> PaletteStyle.FruitSalad
        ThemeStyle.CONTENT -> PaletteStyle.Content
        ThemeStyle.MONOCHROMATIC -> PaletteStyle.Monochrome
        ThemeStyle.FIDELITY -> PaletteStyle.Fidelity
    }

private fun ThemeStyle.labelResId(): Int =
    when (this) {
        ThemeStyle.TONAL_SPOT -> R.string.settings_palette_tonal_spot
        ThemeStyle.VIBRANT -> R.string.settings_palette_vibrant
        ThemeStyle.EXPRESSIVE -> R.string.settings_palette_expressive
        ThemeStyle.SPRITZ -> R.string.monet_style_spritz
        ThemeStyle.RAINBOW -> R.string.monet_style_rainbow
        ThemeStyle.FRUIT_SALAD -> R.string.monet_style_fruit_salad
        ThemeStyle.CONTENT -> R.string.monet_style_content
        ThemeStyle.MONOCHROMATIC -> R.string.settings_palette_monochrome
        ThemeStyle.FIDELITY -> R.string.monet_style_fidelity
    }
