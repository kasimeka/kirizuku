package moe.shizuku.manager.toolbox.monet

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An opaque colour that Monet seeds its palettes from. */
@JvmInline
internal value class SeedColor private constructor(private val rgb: Int) {

    /** `RRGGBB`, upper case: what the overlay setting and the hex field both hold. */
    val hex: String
        get() = rgb.toString(HEX_RADIX).padStart(HEX_DIGITS, '0').uppercase()

    val argb: Int
        get() = OPAQUE or rgb

    fun toHsv(): Hsv {
        val red = channel(RED_SHIFT)
        val green = channel(GREEN_SHIFT)
        val blue = channel(BLUE_SHIFT)
        val max = maxOf(red, green, blue)
        val delta = max - minOf(red, green, blue)
        val sector =
            when {
                delta == 0f -> 0f
                max == red -> ((green - blue) / delta).mod(SECTORS.toFloat())
                max == green -> (blue - red) / delta + 2
                else -> (red - green) / delta + 4
            }
        return Hsv((sector * SECTOR_DEGREES).mod(FULL_TURN), if (max == 0f) 0f else delta / max, max)
    }

    private fun channel(shift: Int): Float = (rgb shr shift and CHANNEL_MAX) / CHANNEL_MAX.toFloat()

    companion object {
        private const val HEX_DIGITS = 6
        private const val HEX_RADIX = 16
        private const val RGB_MASK = 0xFFFFFF
        private const val OPAQUE = -0x1000000
        private const val CHANNEL_MAX = 0xFF
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val BLUE_SHIFT = 0

        fun parse(text: String): SeedColor? {
            val digits = text.trim().removePrefix("#")
            if (digits.length != HEX_DIGITS || !digits.all(::isHexDigit)) return null
            return SeedColor(digits.toInt(HEX_RADIX))
        }

        fun of(argb: Int): SeedColor = SeedColor(argb and RGB_MASK)

        fun fromHsv(hsv: Hsv): SeedColor {
            val chroma = hsv.value * hsv.saturation
            val sector = hsv.hue / SECTOR_DEGREES
            val second = chroma * (1 - abs(sector.mod(2f) - 1))
            val parts = listOf(chroma, second, 0f)
            val (red, green, blue) = SectorParts[sector.toInt().coerceAtMost(SECTORS - 1)].map { parts[it] }
            val lift = hsv.value - chroma
            fun byte(part: Float, shift: Int) = ((part + lift) * CHANNEL_MAX).roundToInt() shl shift
            return SeedColor(byte(red, RED_SHIFT) or byte(green, GREEN_SHIFT) or byte(blue, BLUE_SHIFT))
        }
    }
}

private const val SECTORS = 6
private const val SECTOR_DEGREES = 60f
private const val FULL_TURN = 360f

/** Per 60° sector of hue, which of (chroma, second, none) is red, green and blue. */
private val SectorParts =
    listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(2, 0, 1), listOf(2, 1, 0), listOf(1, 2, 0), listOf(0, 2, 1))

internal fun isHexDigit(char: Char) = char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'

/** Hue in degrees, saturation and value from 0 to 1: the picker's sliders. */
internal data class Hsv(val hue: Float, val saturation: Float, val value: Float) {
    init {
        require(hue >= 0f && hue < FULL_TURN) { "hue $hue" }
        require(saturation in 0f..1f) { "saturation $saturation" }
        require(value in 0f..1f) { "value $value" }
    }
}

/** The platform's `ThemeStyle` names, in its order; the overlay setting stores [platformName]. */
internal enum class ThemeStyle(val platformName: String) {
    TONAL_SPOT("TONAL_SPOT"),
    VIBRANT("VIBRANT"),
    EXPRESSIVE("EXPRESSIVE"),
    SPRITZ("SPRITZ"),
    RAINBOW("RAINBOW"),
    FRUIT_SALAD("FRUIT_SALAD"),
    CONTENT("CONTENT"),
    MONOCHROMATIC("MONOCHROMATIC"),
    FIDELITY("FIDELITY");

    companion object {
        fun parse(name: String): ThemeStyle? = entries.firstOrNull { it.platformName == name.uppercase() }
    }
}

/** What to ask SystemUI to colour the system from. */
internal sealed interface MonetSource {
    data class Preset(val seed: SeedColor, val style: ThemeStyle) : MonetSource

    /** monet.sh's `wallpaper` mode: the platform's own wallpaper colours, always in Tonal spot. */
    data object Wallpaper : MonetSource
}

/** The overlay setting as read back. */
internal sealed interface OverlaySetting {
    /** Never written: the platform colours from the wallpaper. */
    data object Absent : OverlaySetting

    data class Preset(val seed: SeedColor, val style: ThemeStyle?) : OverlaySetting

    data class HomeWallpaper(val style: ThemeStyle?) : OverlaySetting

    /** Not a form this page knows; [raw] is shown as it is, cut at [UNREADABLE_SHOWN_MAX]. */
    data class Unreadable(val raw: String) : OverlaySetting
}

internal const val UNREADABLE_SHOWN_MAX = 300

internal const val OVERLAY_KEY = "theme_customization_overlay_packages"

internal const val READ_OVERLAY_COMMAND = "settings get secure $OVERLAY_KEY"

/** The MIUI wallpaper service, which knows the home screen's colour when the platform's own answer is missing. */
internal const val MIUI_WALLPAPER_COMMAND = "dumpsys activity service com.miui.miwallpaper"

private const val PREFIX = "android.theme.customization."
private const val COLOR_SOURCE = "${PREFIX}color_source"
private const val SYSTEM_PALETTE = "${PREFIX}system_palette"
private const val ACCENT_COLOR = "${PREFIX}accent_color"
private const val THEME_STYLE = "${PREFIX}theme_style"
private const val COLOR_BOTH = "${PREFIX}color_both"
private const val APPLIED_TIMESTAMP = "_applied_timestamp"
private const val SOURCE_PRESET = "preset"
private const val SOURCE_HOME_WALLPAPER = "home_wallpaper"
private const val MILLIS_PER_SECOND = 1000L

/** What monet.sh writes, key for key and in its order; its timestamp is `date +%s` with three zeros. */
internal fun overlayJson(source: MonetSource, appliedAtEpochSeconds: Long): String =
    buildJsonObject {
            when (source) {
                is MonetSource.Preset -> {
                    put(COLOR_SOURCE, SOURCE_PRESET)
                    put(SYSTEM_PALETTE, "FF${source.seed.hex}")
                    put(ACCENT_COLOR, "FF${source.seed.hex}")
                    put(THEME_STYLE, source.style.platformName)
                }
                MonetSource.Wallpaper -> {
                    put(COLOR_SOURCE, SOURCE_HOME_WALLPAPER)
                    put(THEME_STYLE, ThemeStyle.TONAL_SPOT.platformName)
                }
            }
            put(COLOR_BOTH, "1")
            put(APPLIED_TIMESTAMP, appliedAtEpochSeconds * MILLIS_PER_SECOND)
        }
        .toString()

/** The overlay has no single quote in it, so quoting it whole makes it one word however the shell splits. */
internal fun writeOverlayCommand(json: String): String {
    require('\'' !in json) { "quote in overlay" }
    return "settings put secure $OVERLAY_KEY '$json'"
}

/** `settings get` prints `null` for a key never written. */
internal fun parseOverlay(raw: String): OverlaySetting {
    val text = raw.trim()
    return when {
        text.isEmpty() || text == "null" -> OverlaySetting.Absent
        else -> jsonObject(text)?.let(::overlayOf) ?: OverlaySetting.Unreadable(text.take(UNREADABLE_SHOWN_MAX))
    }
}

private fun jsonObject(text: String): JsonObject? =
    try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

/** Null for a form this page does not know. No source at all is the platform's default, the wallpaper. */
private fun overlayOf(json: JsonObject): OverlaySetting? {
    val style = json.string(THEME_STYLE)?.let(ThemeStyle::parse)
    val source = if (COLOR_SOURCE in json) json.string(COLOR_SOURCE) else SOURCE_HOME_WALLPAPER
    return when (source) {
        SOURCE_PRESET ->
            (paletteSeed(json.string(SYSTEM_PALETTE)) ?: paletteSeed(json.string(ACCENT_COLOR)))?.let {
                OverlaySetting.Preset(it, style)
            }
        SOURCE_HOME_WALLPAPER -> OverlaySetting.HomeWallpaper(style)
        else -> null
    }
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** `FFRRGGBB`, sometimes with a hash or in lower case; the alpha is always opaque and dropped. */
private fun paletteSeed(value: String?): SeedColor? {
    val digits = value?.trim()?.removePrefix("#") ?: return null
    return SeedColor.parse(if (digits.length == ARGB_DIGITS) digits.drop(ALPHA_DIGITS) else digits)
}

private const val ARGB_DIGITS = 8
private const val ALPHA_DIGITS = 2

internal fun OverlaySetting.isFrom(source: MonetSource): Boolean =
    when (source) {
        is MonetSource.Preset -> this == OverlaySetting.Preset(source.seed, source.style)
        MonetSource.Wallpaper -> this is OverlaySetting.HomeWallpaper
    }

/** Greedy like monet.sh's grep: the last colour on the first line that has the home screen's (`which=1`). */
private val MiuiPrimaryColor = Regex("which=1, .*primaryColors=\\[WallpaperColors: ([0-9a-f]{8})")

internal fun miuiWallpaperSeed(dumpsys: String): SeedColor? =
    MiuiPrimaryColor.find(dumpsys)?.groupValues?.get(1)?.let { paletteSeed(it) }
