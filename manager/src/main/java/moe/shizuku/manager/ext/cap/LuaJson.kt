package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import org.json.JSONArray
import org.json.JSONObject

/** Lua values as JSON and back. What is nested deeper than [DEPTH_MAX] is left out. */
internal object LuaJson {
    private const val DEPTH_MAX = 16

    fun toJson(value: LuaValue, depth: Int = 0): Any? = if (depth > DEPTH_MAX) null else encode(value, depth + 1)

    private fun encode(value: LuaValue, depthInside: Int): Any =
        when (value) {
            LuaValue.Nil -> JSONObject.NULL
            is LuaValue.Bool -> value.value
            is LuaValue.IntVal -> value.value
            is LuaValue.DoubleVal -> value.value
            is LuaValue.Str -> value.value
            is LuaValue.Bytes -> value.value.decodeToString()
            is LuaValue.Array -> JSONArray().apply { value.items.forEach { put(toJson(it, depthInside)) } }
            is LuaValue.MapVal ->
                JSONObject().apply { value.entries.forEach { (key, item) -> put(key, toJson(item, depthInside)) } }
        }

    fun fromJson(value: Any?, depth: Int = 0): LuaValue =
        if (value == null || value === JSONObject.NULL || depth > DEPTH_MAX) {
            LuaValue.Nil
        } else {
            when (value) {
                is Boolean -> LuaValue.Bool(value)
                is Int -> LuaValue.IntVal(value.toLong())
                is Long -> LuaValue.IntVal(value)
                is Number -> LuaValue.DoubleVal(value.toDouble())
                is JSONArray -> LuaValue.Array((0 until value.length()).map { fromJson(value.opt(it), depth + 1) })
                is JSONObject ->
                    LuaValue.MapVal(value.keys().asSequence().associateWith { fromJson(value.opt(it), depth + 1) })
                else -> LuaValue.Str(value.toString())
            }
        }
}
