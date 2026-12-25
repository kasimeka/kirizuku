package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** Closed registry mapping built-in extension string/plural keys to Android resources for localization parity. */
object ExtensionStrings {
    private val map = mutableMapOf<String, Int>()
    private val plurals = mutableMapOf<String, Int>()

    fun registerAll(entries: Map<String, Int>) {
        synchronized(this) { map.putAll(entries) }
    }

    fun registerPlurals(entries: Map<String, Int>) {
        synchronized(this) { plurals.putAll(entries) }
    }

    @StringRes
    fun resId(key: String): Int? = synchronized(this) { map[key] }

    @PluralsRes
    fun pluralResId(key: String): Int? = synchronized(this) { plurals[key] }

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

    fun resolvePlural(context: Context, key: String, count: Int, args: List<Any>): String {
        val id = pluralResId(key)
        if (id != null) {
            val formatArgs = if (args.isEmpty()) arrayOf<Any>(count) else args.toTypedArray()
            return runCatching { context.resources.getQuantityString(id, count, *formatArgs) }
                .getOrElse { context.resources.getQuantityString(id, count) }
        }
        return if (args.isEmpty()) {
            "$key ($count)"
        } else {
            runCatching { String.format(key, *args.toTypedArray()) }.getOrDefault("$key ($count)")
        }
    }
}
