package moe.shizuku.manager.ext.cap

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.toDynamicScheme
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asDoubleOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.monet.ApplyOutcome
import moe.shizuku.manager.toolbox.monet.Hsv
import moe.shizuku.manager.toolbox.monet.MonetSource
import moe.shizuku.manager.toolbox.monet.MonetSystem
import moe.shizuku.manager.toolbox.monet.OverlaySetting
import moe.shizuku.manager.toolbox.monet.SeedColor
import moe.shizuku.manager.toolbox.monet.ThemeStyle
import moe.shizuku.manager.toolbox.monet.WallpaperSeed
import moe.shizuku.manager.toolbox.monet.WallpaperSeedSource
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `monet` (Material You seed color & style overlay controls). */
class MonetCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.MONET
    override val sliceName: String = "monet"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method in setOf("apply_preset", "apply_wallpaper")

    private val previewTones = listOf(90, 70, 50, 30)

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "read_state" -> {
                ShizukuStateMachine.update()
                val running = ShizukuStateMachine.isRunning()
                val setting = if (running) MonetSystem.read(ShizukuShell) else null
                val dark =
                    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
                val defaultSeed =
                    when (setting) {
                        is OverlaySetting.Preset -> setting.seed
                        else -> SeedColor.of(DEFAULT_SEED_ARGB)
                    }
                val defaultStyle =
                    when (setting) {
                        is OverlaySetting.Preset -> setting.style ?: ThemeStyle.TONAL_SPOT
                        is OverlaySetting.HomeWallpaper -> setting.style ?: ThemeStyle.TONAL_SPOT
                        else -> ThemeStyle.TONAL_SPOT
                    }
                val hsv = defaultSeed.toHsv()
                LuaValue.map(
                    "running" to LuaValue.Bool(running),
                    "dark" to LuaValue.Bool(dark),
                    "applied_text" to LuaValue.Str(describeSetting(setting)),
                    "seed_hex" to LuaValue.Str(defaultSeed.hex),
                    "seed_argb" to LuaValue.of(defaultSeed.argb),
                    "hue" to LuaValue.of(hsv.hue.toDouble()),
                    "saturation" to LuaValue.of(hsv.saturation.toDouble()),
                    "value" to LuaValue.of(hsv.value.toDouble()),
                    "style" to LuaValue.Str(defaultStyle.platformName),
                )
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
                        val strip = previewTones.map { tone -> scheme.primaryPalette.tone(tone) }
                        LuaValue.map(
                            "value" to LuaValue.Str(style.platformName),
                            "label" to LuaValue.Str(context.getString(style.labelResId())),
                            "selected" to LuaValue.Bool(style.platformName == selectedStyle),
                            "surface_argb" to LuaValue.of(scheme.surfaceContainer),
                            "on_surface_argb" to LuaValue.of(scheme.onSurface),
                            "primary_argb" to LuaValue.of(scheme.primary),
                            "on_primary_argb" to LuaValue.of(scheme.onPrimary),
                            "primary_container_argb" to LuaValue.of(scheme.primaryContainer),
                            "on_primary_container_argb" to LuaValue.of(scheme.onPrimaryContainer),
                            "strip_argbs" to LuaValue.Array(strip.map(LuaValue::of)),
                        )
                    }
                )
            }
            "from_hsv" -> {
                val hue = (m["hue"].asDoubleOrNull() ?: 210.0).toFloat().coerceIn(0f, 359.9f)
                val sat = (m["saturation"].asDoubleOrNull() ?: 0.5).toFloat().coerceIn(0f, 1f)
                val value = (m["value"].asDoubleOrNull() ?: 0.8).toFloat().coerceIn(0f, 1f)
                val seed = SeedColor.fromHsv(Hsv(hue, sat, value))
                LuaValue.map("hex" to LuaValue.Str(seed.hex), "argb" to LuaValue.of(seed.argb))
            }
            "parse_hex" -> {
                val seed = SeedColor.parse(m["hex"].asStrOrNull().orEmpty()) ?: return LuaValue.Nil
                val hsv = seed.toHsv()
                LuaValue.map(
                    "hex" to LuaValue.Str(seed.hex),
                    "argb" to LuaValue.of(seed.argb),
                    "hue" to LuaValue.of(hsv.hue.toDouble()),
                    "saturation" to LuaValue.of(hsv.saturation.toDouble()),
                    "value" to LuaValue.of(hsv.value.toDouble()),
                )
            }
            "wallpaper_seed" -> {
                val wm = context.getSystemService(WallpaperManager::class.java)
                val systemArgb =
                    runCatching { wm?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }
                        .getOrNull()
                when (val found = MonetSystem.wallpaperSeed(systemArgb, ShizukuShell)) {
                    is WallpaperSeed.Found -> {
                        val hsv = found.seed.toHsv()
                        val source = if (found.source == WallpaperSeedSource.SYSTEM) "system" else "miui"
                        LuaValue.map(
                            "found" to LuaValue.Bool(true),
                            "source" to LuaValue.Str(source),
                            "hex" to LuaValue.Str(found.seed.hex),
                            "argb" to LuaValue.of(found.seed.argb),
                            "hue" to LuaValue.of(hsv.hue.toDouble()),
                            "saturation" to LuaValue.of(hsv.saturation.toDouble()),
                            "value" to LuaValue.of(hsv.value.toDouble()),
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

    private fun applySource(source: MonetSource): LuaValue {
        val nowSeconds = System.currentTimeMillis() / 1000L
        return when (val outcome = runBlocking { MonetSystem.apply(ShizukuShell, source, nowSeconds) }) {
            is ApplyOutcome.Applied ->
                LuaValue.map(
                    "outcome" to LuaValue.Str("applied"),
                    "applied_text" to LuaValue.Str(describeSetting(outcome.setting)),
                )
            is ApplyOutcome.NotConfirmed ->
                LuaValue.map(
                    "outcome" to LuaValue.Str("not_confirmed"),
                    "applied_text" to LuaValue.Str(describeSetting(outcome.setting)),
                )
            ApplyOutcome.WriteFailed -> LuaValue.map("outcome" to LuaValue.Str("write_failed"))
        }
    }

    private fun describeSetting(setting: OverlaySetting?): String =
        when (setting) {
            null -> context.getString(R.string.monet_applied_unavailable)
            OverlaySetting.Absent -> context.getString(R.string.monet_applied_absent)
            is OverlaySetting.Preset ->
                if (setting.style != null) {
                    context.getString(
                        R.string.monet_applied_preset,
                        setting.seed.hex,
                        context.getString(setting.style.labelResId()),
                    )
                } else {
                    context.getString(R.string.monet_applied_preset_no_style, setting.seed.hex)
                }
            is OverlaySetting.HomeWallpaper ->
                if (setting.style != null) {
                    context.getString(
                        R.string.monet_applied_wallpaper,
                        context.getString(setting.style.labelResId()),
                    )
                } else {
                    context.getString(R.string.monet_applied_wallpaper_no_style)
                }
            is OverlaySetting.Unreadable -> context.getString(R.string.monet_applied_unreadable, setting.raw)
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
    }
}
