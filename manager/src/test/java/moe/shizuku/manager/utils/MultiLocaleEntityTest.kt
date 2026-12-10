package moe.shizuku.manager.utils

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class MultiLocaleEntityTest {

    private val links = MultiLocaleEntity("zh-CN" to "hans", "zh-TW" to "hant", "en" to "en", "fr" to "fr")

    @Test
    fun `a locale's language and region pick their own entry`() {
        assertEquals("hans", links.get(Locale.SIMPLIFIED_CHINESE))
        assertEquals("hant", links.get(Locale.TRADITIONAL_CHINESE))
    }

    @Test
    fun `a language alone picks its entry, or the first of its regions`() {
        assertEquals("fr", links.get(Locale.CANADA_FRENCH))
        assertEquals("hans", links.get(Locale.CHINESE))
    }

    @Test
    fun `any other locale falls back to English, then a default, then the first entry`() {
        assertEquals("en", links.get(Locale.JAPANESE))
        assertEquals("default", MultiLocaleEntity("de" to "de", "default" to "default").get(Locale.JAPANESE))
        assertEquals("de", MultiLocaleEntity("overwrite_default" to "x", "de" to "de").get(Locale.JAPANESE))
        assertEquals(null, MultiLocaleEntity().get(Locale.JAPANESE))
    }
}
