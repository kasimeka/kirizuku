package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Private per-extension key-value preferences backed by `SharedPreferences`. */
class PrefsCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.PREFS
    override val sliceName: String = "prefs"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val prefs = context.getSharedPreferences("ext_prefs_${ctx.extensionId.value}", Context.MODE_PRIVATE)
        val map = args.asMapOrNull().orEmpty()
        val key = map["key"].asStrOrNull()
        return when (method) {
            "get_string" -> {
                val k = requireNotNull(key) { "prefs.get_string requires key" }
                val value = prefs.getString(k, null)
                if (value == null) LuaValue.Nil else LuaValue.Str(value)
            }
            "put_string" -> {
                val k = requireNotNull(key) { "prefs.put_string requires key" }
                val v = map["value"].asStrOrNull()
                prefs.edit { if (v == null) remove(k) else putString(k, v) }
                LuaValue.Bool(true)
            }
            "get_bool" -> {
                val k = requireNotNull(key) { "prefs.get_bool requires key" }
                val default = map["default"].asBoolOrNull() ?: false
                LuaValue.Bool(prefs.getBoolean(k, default))
            }
            "put_bool" -> {
                val k = requireNotNull(key) { "prefs.put_bool requires key" }
                val v = map["value"].asBoolOrNull() ?: false
                prefs.edit { putBoolean(k, v) }
                LuaValue.Bool(true)
            }
            "remove" -> {
                val k = requireNotNull(key) { "prefs.remove requires key" }
                prefs.edit { remove(k) }
                LuaValue.Bool(true)
            }
            else -> throw IllegalArgumentException("unknown prefs method: $method")
        }
    }
}
