package moe.shizuku.manager.ext.cap

import org.junit.Assert.assertEquals
import org.junit.Test

class UserLanguageTest {
    private fun checkTags(language: UserLanguage, vararg expected: String) =
        assertEquals(expected.toList(), language.tags)

    @Test
    fun `the closest tag comes first and the language alone last`() =
        checkTags(UserLanguage("zh", "Hans", "CN", scriptUsual = "Hans"), "zh-Hans-CN", "zh-CN", "zh-Hans", "zh")

    @Test
    fun `a language alone is no answer for another script of it`() =
        checkTags(UserLanguage("zh", "Hant", "TW", scriptUsual = "Hans"), "zh-Hant-TW", "zh-TW", "zh-Hant")
}
