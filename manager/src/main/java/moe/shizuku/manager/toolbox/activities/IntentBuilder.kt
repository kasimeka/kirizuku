package moe.shizuku.manager.toolbox.activities

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import moe.shizuku.manager.R

internal enum class IntentOperation {
    ACTIVITY,
    BROADCAST,
}

internal data class Extra(val key: String, val type: ExtraType, val value: String, val id: Int)

internal enum class ExtraType {
    STRING,
    INT,
    LONG,
    FLOAT,
    DOUBLE,
    BOOLEAN,
}

internal data class Flag(val labelRes: Int, val value: Int)

internal val Flags =
    listOf(
        Flag(R.string.intent_flag_clear_top, Intent.FLAG_ACTIVITY_CLEAR_TOP),
        Flag(R.string.intent_flag_single_top, Intent.FLAG_ACTIVITY_SINGLE_TOP),
        Flag(R.string.intent_flag_clear_task, Intent.FLAG_ACTIVITY_CLEAR_TASK),
        Flag(R.string.intent_flag_new_document, Intent.FLAG_ACTIVITY_NEW_DOCUMENT),
        Flag(R.string.intent_flag_no_animation, Intent.FLAG_ACTIVITY_NO_ANIMATION),
        Flag(R.string.intent_flag_exclude_recents, Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
        Flag(R.string.intent_flag_grant_read, Intent.FLAG_GRANT_READ_URI_PERMISSION),
        Flag(R.string.intent_flag_grant_write, Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
    )

internal data class IntentSpec(
    val action: String = "",
    val data: String = "",
    val type: String = "",
    val component: String = "",
    val packageName: String = "",
    val categories: String = "",
    val extras: List<Extra> = emptyList(),
    val flags: Set<Int> = emptySet(),
) {
    fun build(): Intent {
        val intent = Intent()
        if (action.isNotBlank()) intent.action = action.trim()
        if (data.isNotBlank()) intent.data = data.trim().toUri()
        if (type.isNotBlank()) intent.type = type.trim()

        val namedPackage = packageName.trim()
        if (namedPackage.isNotEmpty()) intent.setPackage(namedPackage)
        componentName(component.trim(), namedPackage)?.let { intent.component = it }

        categories.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { intent.addCategory(it) }
        extras.filterNot { it.key.isBlank() }.forEach { intent.putTypedExtra(it) }
        flags.forEach { intent.addFlags(it) }
        return intent
    }

    companion object {
        fun parseUri(raw: String): IntentSpec? {
            val parsed = runCatching { Intent.parseUri(raw.trim(), Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
            val bundle = parsed.extras
            var nextId = 1
            val extras =
                bundle?.keySet()?.mapNotNull { key -> extraOf(key, bundle.untyped(key), nextId++) }.orEmpty()
            return IntentSpec(
                action = parsed.action.orEmpty(),
                data = parsed.dataString.orEmpty(),
                type = parsed.type.orEmpty(),
                packageName = parsed.`package`.orEmpty(),
                component = parsed.component?.flattenToString().orEmpty(),
                categories = parsed.categories?.joinToString(", ").orEmpty(),
                extras = extras,
                flags = Flags.filter { parsed.flags and it.value != 0 }.map { it.value }.toSet(),
            )
        }
    }
}

internal fun componentName(namedComponent: String, namedPackage: String): ComponentName? {
    if (namedComponent.isEmpty()) return null
    return ComponentName.unflattenFromString(namedComponent)
        ?: namedPackage
            .takeIf { it.isNotEmpty() }
            ?.let { pkg ->
                val cls = if (namedComponent.startsWith(".")) pkg + namedComponent else namedComponent
                ComponentName(pkg, cls)
            }
}

internal fun Intent.putTypedExtra(extra: Extra) {
    val value = extra.value.trim()
    when (extra.type) {
        ExtraType.STRING -> putExtra(extra.key, extra.value)
        ExtraType.INT -> value.toIntOrNull()?.let { putExtra(extra.key, it) }
        ExtraType.LONG -> value.toLongOrNull()?.let { putExtra(extra.key, it) }
        ExtraType.FLOAT -> value.toFloatOrNull()?.let { putExtra(extra.key, it) }
        ExtraType.DOUBLE -> value.toDoubleOrNull()?.let { putExtra(extra.key, it) }
        ExtraType.BOOLEAN -> value.toBooleanStrictOrNull()?.let { putExtra(extra.key, it) }
    }
}

internal fun extraOf(key: String, value: Any?, id: Int): Extra? =
    when (value) {
        is String -> Extra(key, ExtraType.STRING, value, id)
        is Int -> Extra(key, ExtraType.INT, value.toString(), id)
        is Long -> Extra(key, ExtraType.LONG, value.toString(), id)
        is Float -> Extra(key, ExtraType.FLOAT, value.toString(), id)
        is Double -> Extra(key, ExtraType.DOUBLE, value.toString(), id)
        is Boolean -> Extra(key, ExtraType.BOOLEAN, value.toString(), id)
        else -> null
    }

@Suppress("DEPRECATION") internal fun Bundle.untyped(key: String): Any? = get(key)
