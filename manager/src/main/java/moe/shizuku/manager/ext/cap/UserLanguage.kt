package moe.shizuku.manager.ext.cap

import android.content.Context
import android.icu.util.ULocale
import android.os.LocaleList

/** A language of the user's, with the script and region Android assumes when the user did not name them. */
internal data class UserLanguage(
    val language: String,
    val script: String,
    val region: String,
    val scriptUsual: String,
) {
    /**
     * The tags a translation for it may be written under, the closest first. A language alone means its usual script:
     * `zh` is simplified, and no answer for `zh-Hant`.
     */
    val tags: List<String>
        get() {
            val exact = listOf("$language-$script-$region", "$language-$region", "$language-$script")
            return if (script == scriptUsual) exact + language else exact
        }

    companion object {
        fun of(locales: LocaleList): List<UserLanguage> =
            (0 until locales.size()).map { index ->
                val full = ULocale.addLikelySubtags(ULocale.forLocale(locales[index]))
                val usual = ULocale.addLikelySubtags(ULocale(full.language))
                UserLanguage(full.language, full.script, full.country, usual.script)
            }
    }
}

/** Of all the user's languages, the closest first. */
internal fun userLanguageTags(context: Context): List<String> =
    UserLanguage.of(context.resources.configuration.locales).flatMap { it.tags }.distinct()
