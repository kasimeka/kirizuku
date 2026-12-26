package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.core.content.edit
import java.io.File
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Private per-extension key-value settings stored inside each extension's isolated directory
 * (`<filesDir>/extension_data/<id>/prefs.json`).
 */
class PrefsCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.PREFS
    override val sliceName: String = "prefs"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        val key = map["key"].asStrOrNull()
        val id = ctx.extensionId
        return synchronized(lock) {
            val prefs = load(id)
            when (method) {
                "get_bool" -> {
                    val k = requireNotNull(key) { "prefs.get_bool requires key" }
                    val default = map["default"].asBoolOrNull() ?: false
                    LuaValue.Bool(prefs.optBoolean(k, default))
                }
                "put_bool" -> {
                    val k = requireNotNull(key) { "prefs.put_bool requires key" }
                    val v = map["value"].asBoolOrNull() ?: false
                    prefs.put(k, v)
                    LuaValue.Bool(save(id, prefs))
                }
                "get_str" -> {
                    val k = requireNotNull(key) { "prefs.get_str requires key" }
                    if (prefs.has(k) && !prefs.isNull(k)) {
                        LuaValue.Str(prefs.optString(k, ""))
                    } else {
                        map["default"].asStrOrNull()?.let(LuaValue::Str) ?: LuaValue.Nil
                    }
                }
                "put_str" -> {
                    val k = requireNotNull(key) { "prefs.put_str requires key" }
                    val v = map["value"].asStrOrNull() ?: ""
                    prefs.put(k, v)
                    LuaValue.Bool(save(id, prefs))
                }
                "get_json" -> {
                    val k = requireNotNull(key) { "prefs.get_json requires key" }
                    if (!prefs.has(k) || prefs.isNull(k)) LuaValue.Nil
                    else jsonToLua(prefs.opt(k), 0)
                }
                "put_json" -> {
                    val k = requireNotNull(key) { "prefs.put_json requires key" }
                    val v = map["value"] ?: LuaValue.Nil
                    prefs.put(k, luaToJson(v, 0) ?: JSONObject.NULL)
                    LuaValue.Bool(save(id, prefs))
                }
                "delete" -> {
                    val k = requireNotNull(key) { "prefs.delete requires key" }
                    val removed = prefs.remove(k) != null
                    if (removed) save(id, prefs)
                    LuaValue.Bool(removed)
                }
                "keys" -> LuaValue.Array(prefs.keys().asSequence().map(LuaValue::Str).toList())
                else -> throw IllegalArgumentException("unknown prefs method: $method")
            }
        }
    }

    private fun load(id: ExtensionId): JSONObject {
        val file = prefsFile(context, id) ?: return JSONObject()
        if (file.isFile && file.length() <= PREFS_BYTES_MAX) {
            return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
        }
        // One-time migration from legacy flat SharedPreferences.
        val legacy = context.getSharedPreferences(LEGACY_PREFIX + id.value, Context.MODE_PRIVATE)
        val migrated = JSONObject()
        if (legacy.all.isNotEmpty()) {
            legacy.all.forEach { (k, v) -> if (v is Boolean) migrated.put(k, v) }
            save(id, migrated)
            legacy.edit { clear() }
        }
        return migrated
    }

    private fun save(id: ExtensionId, json: JSONObject): Boolean {
        val file = prefsFile(context, id) ?: return false
        val dir = file.parentFile ?: return false
        if (!dir.exists() && !dir.mkdirs()) return false
        val payload = json.toString().toByteArray(Charsets.UTF_8)
        if (payload.size > PREFS_BYTES_MAX) return false
        val tmp = File(dir, "prefs.json.tmp")
        tmp.writeBytes(payload)
        if (!tmp.renameTo(file)) {
            file.writeBytes(payload)
            tmp.delete()
        }
        return true
    }

    companion object {
        private const val DATA_ROOT_DIR = "extension_data"
        private const val PREFS_FILE_NAME = "prefs.json"
        private const val LEGACY_PREFIX = "ext_prefs_"
        private const val PREFS_BYTES_MAX = 256 * 1024
        private const val JSON_DEPTH_MAX = 16
        private val lock = Any()

        internal fun luaToJson(value: LuaValue, depth: Int): Any? {
            if (depth > JSON_DEPTH_MAX) return null
            return when (value) {
                LuaValue.Nil -> JSONObject.NULL
                is LuaValue.Bool -> value.value
                is LuaValue.IntVal -> value.value
                is LuaValue.DoubleVal -> value.value
                is LuaValue.Str -> value.value
                is LuaValue.Bytes -> value.value.decodeToString()
                is LuaValue.Array -> JSONArray().apply { value.items.forEach { put(luaToJson(it, depth + 1)) } }
                is LuaValue.MapVal ->
                    JSONObject().apply { value.entries.forEach { (k, v) -> put(k, luaToJson(v, depth + 1)) } }
            }
        }

        internal fun jsonToLua(value: Any?, depth: Int): LuaValue {
            if (value == null || value === JSONObject.NULL || depth > JSON_DEPTH_MAX) return LuaValue.Nil
            return when (value) {
                is Boolean -> LuaValue.Bool(value)
                is Int -> LuaValue.IntVal(value.toLong())
                is Long -> LuaValue.IntVal(value)
                is Double -> LuaValue.DoubleVal(value)
                is Float -> LuaValue.DoubleVal(value.toDouble())
                is Number -> LuaValue.DoubleVal(value.toDouble())
                is String -> LuaValue.Str(value)
                is JSONArray ->
                    LuaValue.Array((0 until value.length()).map { i -> jsonToLua(value.opt(i), depth + 1) })
                is JSONObject ->
                    LuaValue.MapVal(value.keys().asSequence().associateWith { k -> jsonToLua(value.opt(k), depth + 1) })
                else -> LuaValue.Str(value.toString())
            }
        }

        /** Returns the canonical isolated data directory for [id], or null if the path escapes `extension_data/`. */
        fun dataDir(context: Context, id: ExtensionId): File? {
            val root = File(context.applicationContext.filesDir, DATA_ROOT_DIR).canonicalFile
            val target = File(root, id.value).canonicalFile
            return target.takeIf { it.parentFile == root }
        }

        fun clearData(context: Context, id: ExtensionId) {
            synchronized(lock) {
                dataDir(context, id)?.deleteRecursively()
                context.getSharedPreferences(LEGACY_PREFIX + id.value, Context.MODE_PRIVATE).edit { clear() }
            }
        }

        private fun prefsFile(context: Context, id: ExtensionId): File? =
            dataDir(context, id)?.let { File(it, PREFS_FILE_NAME) }
    }
}
