package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.annotation.StringRes

/** Closed registry mapping built-in extension string keys to Android string resources for localization parity. */
object ExtensionStrings {
    private val map = mutableMapOf<String, Int>()

    fun registerAll(entries: Map<String, Int>) {
        synchronized(this) { map.putAll(entries) }
    }

    @StringRes
    fun resId(key: String): Int? = synchronized(this) { map[key] }

    fun resolve(context: Context, key: String, args: List<Any>): String {
        val id = resId(key)
        if (id != null) {
            return if (args.isEmpty()) {
                context.getString(id)
            } else {
                runCatching { context.getString(id, *args.toTypedArray()) }.getOrElse { context.getString(id) }
            }
        }
        return if (args.isEmpty()) {
            key
        } else {
            runCatching { String.format(key, *args.toTypedArray()) }.getOrDefault(key)
        }
    }
}
