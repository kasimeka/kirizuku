package moe.shizuku.manager.storage

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** A value of a preferences file with its type, which JSON alone does not tell. */
sealed interface PreferenceValue {
    data class Bool(val value: Boolean) : PreferenceValue

    data class Text(val value: String) : PreferenceValue

    data class Whole(val value: Int) : PreferenceValue

    data class Long(val value: kotlin.Long) : PreferenceValue

    data class Real(val value: Float) : PreferenceValue

    data class Texts(val value: Set<String>) : PreferenceValue
}

private const val TYPE = "type"
private const val VALUE = "value"

internal fun SharedPreferences.Editor.put(key: String, value: PreferenceValue): SharedPreferences.Editor =
    when (value) {
        is PreferenceValue.Bool -> putBoolean(key, value.value)
        is PreferenceValue.Text -> putString(key, value.value)
        is PreferenceValue.Whole -> putInt(key, value.value)
        is PreferenceValue.Long -> putLong(key, value.value)
        is PreferenceValue.Real -> putFloat(key, value.value)
        is PreferenceValue.Texts -> putStringSet(key, value.value)
    }

/** Null for what preferences cannot hold. */
internal fun preferenceValueOf(raw: Any?): PreferenceValue? =
    when (raw) {
        is Boolean -> PreferenceValue.Bool(raw)
        is String -> PreferenceValue.Text(raw)
        is Int -> PreferenceValue.Whole(raw)
        is Long -> PreferenceValue.Long(raw)
        is Float -> PreferenceValue.Real(raw).takeIf { raw.isFinite() }
        is Set<*> -> raw.filterIsInstance<String>().toSet().takeIf { it.size == raw.size }?.let(PreferenceValue::Texts)
        else -> null
    }

internal fun PreferenceValue.toJson(): JSONObject {
    val (type, raw) =
        when (this) {
            is PreferenceValue.Bool -> "boolean" to value
            is PreferenceValue.Text -> "string" to value
            is PreferenceValue.Whole -> "int" to value
            is PreferenceValue.Long -> "long" to value
            is PreferenceValue.Real -> "float" to value
            is PreferenceValue.Texts -> "string_set" to JSONArray(value.sorted())
        }
    return JSONObject().put(TYPE, type).put(VALUE, raw)
}

/** Null when [json] is not one of [toJson]'s. */
internal fun preferenceValueOf(json: JSONObject): PreferenceValue? {
    val raw = json.opt(VALUE)
    return when (json.optString(TYPE)) {
        "boolean" -> (raw as? Boolean)?.let(PreferenceValue::Bool)
        "string" -> (raw as? String)?.let(PreferenceValue::Text)
        "int" -> (raw as? Number)?.let { PreferenceValue.Whole(it.toInt()) }
        "long" -> (raw as? Number)?.let { PreferenceValue.Long(it.toLong()) }
        "float" -> (raw as? Number)?.toFloat()?.takeIf(Float::isFinite)?.let(PreferenceValue::Real)
        "string_set" -> (raw as? JSONArray)?.strings()?.let(PreferenceValue::Texts)
        else -> null
    }
}

/** Null when one of them is not a string. */
internal fun JSONArray.strings(): Set<String>? {
    val items = (0 until length()).map { opt(it) as? String }
    return if (null in items) null else items.filterNotNull().toSet()
}
