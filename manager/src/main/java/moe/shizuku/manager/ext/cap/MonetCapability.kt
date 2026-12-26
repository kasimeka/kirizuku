package moe.shizuku.manager.ext.cap

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.toDynamicScheme
import com.materialkolor.palettes.TonalPalette
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.monet.ApplyOutcome
import moe.shizuku.manager.toolbox.monet.MonetSource
import moe.shizuku.manager.toolbox.monet.MonetSystem
import moe.shizuku.manager.toolbox.monet.OverlaySetting
import moe.shizuku.manager.toolbox.monet.SeedColor
import moe.shizuku.manager.toolbox.monet.ThemeStyle
import moe.shizuku.manager.toolbox.monet.WallpaperSeed
import moe.shizuku.manager.toolbox.monet.WallpaperSeedSource
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * Capability provider for `monet` — exposes raw Android overlay setting, full Material 3 `DynamicScheme`
 * generation, wallpaper seed color extraction, and privileged overlay writes.
 */
class MonetCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.MONET
    override val sliceName: String = "monet"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method in setOf("apply_preset", "apply_wallpaper")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "read_setting" -> {
                ShizukuStateMachine.update()
                val running = ShizukuStateMachine.isRunning()
                val setting = if (running) MonetSystem.read(ShizukuShell) else null
                val dark =
                    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
                encodeSetting(setting, running, dark)
            }
            "preview_styles" -> {
                val seedArgb = m["seed_argb"].asIntOrNull() ?: DEFAULT_SEED_ARGB
                val dark = m["dark"].asBoolOrNull() == true
                val selectedStyle = m["selected"].asStrOrNull() ?: ThemeStyle.TONAL_SPOT.platformName
                val seed = SeedColor.of(seedArgb)
                LuaValue.Array(
                    ThemeStyle.entries.map { style ->
                        val scheme =
                            Color(seed.argb).toDynamicScheme(
                                isDark = dark,
                                style = style.toPaletteStyle(),
                                specVersion = ColorSpec.SpecVersion.SPEC_2021,
                            )
                        fun paletteMap(palette: TonalPalette): LuaValue =
                            LuaValue.MapVal(PALETTE_TONES.associate { t -> t.toString() to LuaValue.of(palette.tone(t)) })
                        LuaValue.map(
                            "value" to LuaValue.Str(style.platformName),
                            "label" to LuaValue.Str(context.getString(style.labelResId())),
                            "selected" to LuaValue.Bool(style.platformName == selectedStyle),
                            "roles" to
                                LuaValue.map(
                                    "primary" to LuaValue.of(scheme.primary),
                                    "on_primary" to LuaValue.of(scheme.onPrimary),
                                    "primary_container" to LuaValue.of(scheme.primaryContainer),
                                    "on_primary_container" to LuaValue.of(scheme.onPrimaryContainer),
                                    "secondary" to LuaValue.of(scheme.secondary),
                                    "on_secondary" to LuaValue.of(scheme.onSecondary),
                                    "secondary_container" to LuaValue.of(scheme.secondaryContainer),
                                    "on_secondary_container" to LuaValue.of(scheme.onSecondaryContainer),
                                    "tertiary" to LuaValue.of(scheme.tertiary),
                                    "on_tertiary" to LuaValue.of(scheme.onTertiary),
                                    "tertiary_container" to LuaValue.of(scheme.tertiaryContainer),
                                    "on_tertiary_container" to LuaValue.of(scheme.onTertiaryContainer),
                                    "error" to LuaValue.of(scheme.error),
                                    "on_error" to LuaValue.of(scheme.onError),
                                    "error_container" to LuaValue.of(scheme.errorContainer),
                                    "on_error_container" to LuaValue.of(scheme.onErrorContainer),
                                    "background" to LuaValue.of(scheme.background),
                                    "on_background" to LuaValue.of(scheme.onBackground),
                                    "surface" to LuaValue.of(scheme.surface),
                                    "on_surface" to LuaValue.of(scheme.onSurface),
                                    "surface_variant" to LuaValue.of(scheme.surfaceVariant),
                                    "on_surface_variant" to LuaValue.of(scheme.onSurfaceVariant),
                                    "surface_dim" to LuaValue.of(scheme.surfaceDim),
                                    "surface_bright" to LuaValue.of(scheme.surfaceBright),
                                    "surface_container_lowest" to LuaValue.of(scheme.surfaceContainerLowest),
                                    "surface_container_low" to LuaValue.of(scheme.surfaceContainerLow),
                                    "surface_container" to LuaValue.of(scheme.surfaceContainer),
                                    "surface_container_high" to LuaValue.of(scheme.surfaceContainerHigh),
                                    "surface_container_highest" to LuaValue.of(scheme.surfaceContainerHighest),
                                    "outline" to LuaValue.of(scheme.outline),
                                    "outline_variant" to LuaValue.of(scheme.outlineVariant),
                                    "inverse_surface" to LuaValue.of(scheme.inverseSurface),
                                    "inverse_on_surface" to LuaValue.of(scheme.inverseOnSurface),
                                    "inverse_primary" to LuaValue.of(scheme.inversePrimary),
                                    "scrim" to LuaValue.of(scheme.scrim),
                                    "shadow" to LuaValue.of(scheme.shadow),
                                ),
                            "palettes" to
                                LuaValue.map(
                                    "primary" to paletteMap(scheme.primaryPalette),
                                    "secondary" to paletteMap(scheme.secondaryPalette),
                                    "tertiary" to paletteMap(scheme.tertiaryPalette),
                                    "error" to paletteMap(scheme.errorPalette),
                                    "neutral" to paletteMap(scheme.neutralPalette),
                                    "neutral_variant" to paletteMap(scheme.neutralVariantPalette),
                                ),
                        )
                    }
                )
            }
            "wallpaper_seed" -> {
                val wm = context.getSystemService(WallpaperManager::class.java)
                val systemArgb =
                    runCatching { wm?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }
                        .getOrNull()
                when (val found = MonetSystem.wallpaperSeed(systemArgb, ShizukuShell)) {
                    is WallpaperSeed.Found -> {
                        val source = if (found.source == WallpaperSeedSource.SYSTEM) "system" else "miui"
                        LuaValue.map(
                            "found" to LuaValue.Bool(true),
                            "source" to LuaValue.Str(source),
                            "hex" to LuaValue.Str(found.seed.hex),
                            "argb" to LuaValue.of(found.seed.argb),
                        )
                    }
                    WallpaperSeed.NotFound -> LuaValue.map("found" to LuaValue.Bool(false))
                }
            }
            "apply_preset" -> {
                val seed = SeedColor.parse(m["hex"].asStrOrNull().orEmpty())
                    ?: return LuaValue.map("outcome" to LuaValue.Str("write_failed"))
                val style = ThemeStyle.parse(m["style"].asStrOrNull().orEmpty()) ?: ThemeStyle.TONAL_SPOT
                applySource(MonetSource.Preset(seed, style))
            }
            "apply_wallpaper" -> applySource(MonetSource.Wallpaper)
            else -> throw IllegalArgumentException("unknown monet method: $method")
        }
    }

    private fun encodeSetting(setting: OverlaySetting?, running: Boolean, dark: Boolean): LuaValue {
        val base = listOf("running" to LuaValue.Bool(running), "dark" to LuaValue.Bool(dark))
        val fields =
            when (setting) {
                null -> listOf("source" to LuaValue.Str("unavailable"))
                OverlaySetting.Absent -> listOf("source" to LuaValue.Str("absent"))
                is OverlaySetting.Preset ->
                    listOf(
                        "source" to LuaValue.Str("preset"),
                        "seed_hex" to LuaValue.Str(setting.seed.hex),
                        "seed_argb" to LuaValue.of(setting.seed.argb),
                        "style" to (setting.style?.platformName?.let(LuaValue::Str) ?: LuaValue.Nil),
                    )
                is OverlaySetting.HomeWallpaper ->
                    listOf(
                        "source" to LuaValue.Str("wallpaper"),
                        "style" to (setting.style?.platformName?.let(LuaValue::Str) ?: LuaValue.Nil),
                    )
                is OverlaySetting.Unreadable ->
                    listOf("source" to LuaValue.Str("unreadable"), "raw" to LuaValue.Str(setting.raw))
            }
        return LuaValue.MapVal((base + fields).toMap())
    }

    private fun applySource(source: MonetSource): LuaValue {
        val nowSeconds = System.currentTimeMillis() / 1000L
        return when (runBlocking { MonetSystem.apply(ShizukuShell, source, nowSeconds) }) {
            is ApplyOutcome.Applied -> LuaValue.map("outcome" to LuaValue.Str("applied"))
            is ApplyOutcome.NotConfirmed -> LuaValue.map("outcome" to LuaValue.Str("not_confirmed"))
            ApplyOutcome.WriteFailed -> LuaValue.map("outcome" to LuaValue.Str("write_failed"))
        }
    }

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

    private companion object {
        const val DEFAULT_SEED_ARGB = 0xFF3F51B5.toInt()
        val PALETTE_TONES = listOf(0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100)
    }
}
