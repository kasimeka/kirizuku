package moe.shizuku.manager.toolbox.monet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetCoreTest {

    private fun seed(hex: String) = requireNotNull(SeedColor.parse(hex))

    @Test
    fun `a seed is six hex digits, with or without a hash, in either case`() {
        assertEquals("B388FF", SeedColor.parse("b388ff")?.hex)
        assertEquals("B388FF", SeedColor.parse(" #B388ff ")?.hex)
        assertEquals("00000A", SeedColor.parse("00000a")?.hex)
    }

    @Test
    fun `anything else is not a seed`() {
        listOf("", "#", "B388F", "B388FFF", "FFB388FF", "G388FF", "+388FF", "-388FF", "B3 8FF").forEach {
            assertNull(it, SeedColor.parse(it))
        }
    }

    @Test
    fun `a seed from a colour drops the alpha`() {
        assertEquals("B388FF", SeedColor.of(0x00B388FF).hex)
        assertEquals("B388FF", SeedColor.of(0xFFB388FF.toInt()).hex)
        assertEquals(0xFFB388FF.toInt(), seed("B388FF").argb)
    }

    @Test
    fun `hue and saturation round-trip through a seed`() {
        listOf("FF0000", "00FF00", "0000FF", "B388FF", "6750A4", "000000", "FFFFFF", "808080").forEach { hex ->
            assertEquals(hex, SeedColor.fromHsv(seed(hex).toHsv()).hex)
        }
        val violet = seed("B388FF").toHsv()
        assertEquals(261.7f, violet.hue, 0.1f)
        assertEquals(0.47f, violet.saturation, 0.01f)
        assertEquals(1f, violet.value, 0.001f)
    }

    @Test
    fun `the overlay for a seed is what monet sh writes`() {
        val json =
            overlayJson(MonetSource.Preset(seed("b388ff"), ThemeStyle.VIBRANT), appliedAtEpochSeconds = 1_700_000_000)
        assertEquals(
            """{"android.theme.customization.color_source":"preset",""" +
                """"android.theme.customization.system_palette":"FFB388FF",""" +
                """"android.theme.customization.accent_color":"FFB388FF",""" +
                """"android.theme.customization.theme_style":"VIBRANT",""" +
                """"android.theme.customization.color_both":"1",""" +
                """"_applied_timestamp":1700000000000}""",
            json,
        )
    }

    @Test
    fun `the overlay for the wallpaper is monet sh's wallpaper mode`() {
        assertEquals(
            """{"android.theme.customization.color_source":"home_wallpaper",""" +
                """"android.theme.customization.theme_style":"TONAL_SPOT",""" +
                """"android.theme.customization.color_both":"1",""" +
                """"_applied_timestamp":1700000000000}""",
            overlayJson(MonetSource.Wallpaper, appliedAtEpochSeconds = 1_700_000_000),
        )
    }

    @Test
    fun `the write command quotes the overlay as one shell word`() {
        val json = overlayJson(MonetSource.Wallpaper, appliedAtEpochSeconds = 1)
        assertEquals("settings put secure theme_customization_overlay_packages '$json'", writeOverlayCommand(json))
    }

    @Test
    fun `what was written reads back as the same choice`() {
        everySource(seed("6750A4")).forEach { source ->
            val read = parseOverlay(overlayJson(source, appliedAtEpochSeconds = 1))
            assertTrue("$source read as $read", read.isFrom(source))
        }
    }

    @Test
    fun `a preset reads as its seed and style`() {
        val read =
            parseOverlay(
                """{"android.theme.customization.color_source":"preset",""" +
                    """"android.theme.customization.system_palette":"ff1b6ef3",""" +
                    """"android.theme.customization.theme_style":"EXPRESSIVE","_applied_timestamp":1}"""
            )
        assertEquals(OverlaySetting.Preset(seed("1B6EF3"), ThemeStyle.EXPRESSIVE), read)
    }

    @Test
    fun `a preset without a palette falls back to the accent colour`() {
        val read =
            parseOverlay(
                """{"android.theme.customization.color_source":"preset",""" +
                    """"android.theme.customization.accent_color":"#FF00FF00"}"""
            )
        assertEquals(OverlaySetting.Preset(seed("00FF00"), style = null), read)
    }

    @Test
    fun `a preset with a different seed or style is not the choice`() {
        val read = parseOverlay(overlayJson(MonetSource.Preset(seed("B388FF"), ThemeStyle.VIBRANT), 1))
        assertFalse(read.isFrom(MonetSource.Preset(seed("B388FE"), ThemeStyle.VIBRANT)))
        assertFalse(read.isFrom(MonetSource.Preset(seed("B388FF"), ThemeStyle.TONAL_SPOT)))
        assertFalse(read.isFrom(MonetSource.Wallpaper))
    }

    @Test
    fun `the wallpaper reads as the wallpaper, with its style`() {
        assertEquals(
            OverlaySetting.HomeWallpaper(ThemeStyle.SPRITZ),
            parseOverlay(
                """{"android.theme.customization.color_source":"home_wallpaper",""" +
                    """"android.theme.customization.theme_style":"SPRITZ"}"""
            ),
        )
    }

    @Test
    fun `no source at all is the platform's default, the wallpaper`() {
        assertEquals(OverlaySetting.HomeWallpaper(style = null), parseOverlay("""{"_applied_timestamp":1}"""))
    }

    @Test
    fun `a setting never written is absent`() {
        assertEquals(OverlaySetting.Absent, parseOverlay("null"))
        assertEquals(OverlaySetting.Absent, parseOverlay(" "))
    }

    @Test
    fun `anything else is unreadable, and says what it was`() {
        listOf(
                "{not json",
                "[1,2]",
                """{"android.theme.customization.color_source":"preset"}""",
                """{"android.theme.customization.color_source":"preset","android.theme.customization.system_palette":"xyz"}""",
                """{"android.theme.customization.color_source":"lock_wallpaper"}""",
                """{"android.theme.customization.color_source":7}""",
            )
            .forEach { raw -> assertEquals(raw, OverlaySetting.Unreadable(raw), parseOverlay(raw)) }
    }

    @Test
    fun `an unknown style is no style`() {
        val read =
            parseOverlay(
                """{"android.theme.customization.color_source":"home_wallpaper",""" +
                    """"android.theme.customization.theme_style":"SPARKLY"}"""
            )
        assertEquals(OverlaySetting.HomeWallpaper(style = null), read)
    }

    @Test
    fun `an unreadable setting keeps only so much of what it was`() {
        val raw = "x".repeat(UNREADABLE_SHOWN_MAX * 2)
        val read = parseOverlay(raw) as OverlaySetting.Unreadable
        assertEquals(UNREADABLE_SHOWN_MAX, read.raw.length)
    }

    @Test
    fun `the MIUI wallpaper service's primary colour, without its alpha`() {
        val dump =
            """
            WallpaperService state:
              mEngine which=2, primaryColors=[WallpaperColors: ff111111, ff222222]
              mEngine which=1, mWidth=1080 primaryColors=[WallpaperColors: ff4a6b8c, ff000000], secondary
              mEngine which=1, primaryColors=[WallpaperColors: ff999999]
            """
                .trimIndent()
        assertEquals(seed("4A6B8C"), miuiWallpaperSeed(dump))
    }

    @Test
    fun `greedy like grep, the last colour on the first matching line`() {
        val dump = "which=1, primaryColors=[WallpaperColors: ff010101] primaryColors=[WallpaperColors: ff020202]"
        assertEquals(seed("020202"), miuiWallpaperSeed(dump))
    }

    @Test
    fun `no home screen colour in the dump is no seed`() {
        assertNull(miuiWallpaperSeed(""))
        assertNull(miuiWallpaperSeed("which=2, primaryColors=[WallpaperColors: ff4a6b8c]"))
        assertNull(miuiWallpaperSeed("which=1, primaryColors=[WallpaperColors: FF4A6B8C]"))
    }

    @Test
    fun `style names are the platform's`() {
        assertEquals(
            listOf(
                "TONAL_SPOT",
                "VIBRANT",
                "EXPRESSIVE",
                "SPRITZ",
                "RAINBOW",
                "FRUIT_SALAD",
                "CONTENT",
                "MONOCHROMATIC",
                "FIDELITY",
            ),
            ThemeStyle.entries.map { it.platformName },
        )
        assertEquals(ThemeStyle.FRUIT_SALAD, ThemeStyle.parse("fruit_salad"))
        assertNull(ThemeStyle.parse("SPARKLY"))
    }

    private fun everySource(seed: SeedColor): List<MonetSource> =
        ThemeStyle.entries.map { MonetSource.Preset(seed, it) } + MonetSource.Wallpaper
}
