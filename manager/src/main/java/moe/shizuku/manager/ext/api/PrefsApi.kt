package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.cap.ExtensionPrefs
import moe.shizuku.manager.ext.cap.LuaJson
import moe.shizuku.manager.ext.vm.LuaValue

private const val KEY_LENGTH_MAX = 256

/** An extension's own settings: any value of Lua that JSON can hold, under a key. */
internal fun prefsApi(app: Context): ApiNamespace {
    val store = ExtensionPrefs(app)
    return apiNamespace("prefs") {
        on("get") {
            val key = args.text("key", KEY_LENGTH_MAX)
            store.use(context.extensionId) { prefs ->
                if (prefs.isNull(key)) args.raw("default") ?: LuaValue.Nil else LuaJson.fromJson(prefs.opt(key))
            }
        }
        on("set") {
            val key = args.text("key", KEY_LENGTH_MAX)
            val value = args.raw("value") ?: refuse(ApiErrorCode.INVALID, "'value' is required: delete a key instead")
            store.use(context.extensionId) { prefs ->
                prefs.put(key, LuaJson.toJson(value))
                if (!store.save(context.extensionId, prefs)) {
                    refuse(ApiErrorCode.TOO_LARGE, "the settings of one extension are at most 256 KiB")
                }
            }
            LuaValue.Nil
        }
        on("delete") {
            val key = args.text("key", KEY_LENGTH_MAX)
            store.use(context.extensionId) { prefs ->
                val known = prefs.remove(key) != null
                if (known) changed(store.save(context.extensionId, prefs), "the settings could not be written")
                known.lua()
            }
        }
        on("keys") { store.use(context.extensionId) { prefs -> prefs.keys().asSequence().toList() }.lua { it.lua() } }
    }
}
