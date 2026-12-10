package moe.shizuku.manager.utils

import java.util.Locale

/** One string per locale (`zh-CN`, `en`, ...), picked for a locale the way a resource would be. */
class MultiLocaleEntity(vararg entries: Pair<String, String>) {

    private val byLocale: Map<String, String> = entries.toMap(LinkedHashMap())

    fun get(): String? = get(Locale.getDefault())

    fun get(locale: Locale): String? {
        if (byLocale.isEmpty()) return null
        val language = locale.language
        val region = locale.country
        val full = if (region.isEmpty()) language else "${language}_$region"
        val key =
            byLocale.keys.firstOrNull { it.replace('-', '_') == full } // fully matched
            ?: byLocale.keys.firstOrNull { it == language } // a language-only key
                ?: byLocale.keys.firstOrNull { it.startsWith(language) } // a language_region key, by its language
                ?: "en".takeIf { it in byLocale }
                ?: "default".takeIf { it in byLocale }
                ?: byLocale.keys.firstOrNull { it != "overwrite_default" }
        return key?.let(byLocale::get)
    }
}
