package moe.shizuku.manager.ext.cap

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.icu.text.PluralRules
import android.icu.util.ULocale
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import androidx.core.net.toUri
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asLongOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

class AppCoreFunctions(private val context: Context) : CoreFunctions {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "toast" -> {
                val msg = map["message"].asStrOrNull().orEmpty()
                mainHandler.post { Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show() }
                LuaValue.Nil
            }
            "languages" -> userLanguageTags(context).map { it.lua() }.let(LuaValue::Array)
            "plural_form" -> {
                val language = requireNotNull(map["language"].asStrOrNull()) { "plural_form needs a 'language'" }
                val count = requireNotNull(map["count"].asLongOrNull()) { "plural_form needs a 'count'" }
                PluralRules.forLocale(ULocale.forLanguageTag(language)).select(count.toDouble()).lua()
            }
            "shizuku_status" -> {
                ShizukuStateMachine.update()
                val running = ShizukuStateMachine.isRunning()
                val uid = if (running) runCatching { Shizuku.requireServer().uid }.getOrNull() else null
                record("running" to running.lua(), "uid" to uid?.lua())
            }
            "clipboard_copy" -> {
                val text = map["text"].asStrOrNull().orEmpty()
                val sensitive = map["sensitive"].asBoolOrNull() == true
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText(ctx.extensionId.value, text)
                if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras =
                        PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                }
                mainHandler.post { cm.setPrimaryClip(clip) }
                LuaValue.Bool(true)
            }
            "clipboard_read" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text =
                    runCatching {
                            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        }
                        .getOrNull()
                text?.let(LuaValue::Str) ?: LuaValue.Nil
            }
            "read_uri" -> {
                val uriStr = map["uri"].asStrOrNull()?.takeIf { it in ctx.pickedUris } ?: return LuaValue.Nil
                val bytes =
                    runCatching {
                            context.contentResolver.openInputStream(uriStr.toUri())?.use {
                                ExtensionStore.readBounded(it, URI_BYTES_MAX)
                            }
                        }
                        .getOrNull() ?: return LuaValue.Nil
                LuaValue.Str(bytes.toString(Charsets.UTF_8))
            }
            "write_uri" -> {
                val uriStr = map["uri"].asStrOrNull()?.takeIf { it in ctx.pickedUris } ?: return LuaValue.Bool(false)
                val bytes = map["text"].asStrOrNull().orEmpty().toByteArray(Charsets.UTF_8)
                if (bytes.size > URI_BYTES_MAX) return LuaValue.Bool(false)
                val wrote =
                    runCatching {
                            context.contentResolver.openOutputStream(uriStr.toUri())?.use { it.write(bytes) } != null
                        }
                        .getOrDefault(false)
                LuaValue.Bool(wrote)
            }
            "json_encode" -> {
                val encoded = LuaJson.toJson(map["value"] ?: LuaValue.Nil)
                when (encoded) {
                    is JSONObject -> LuaValue.Str(encoded.toString())
                    is JSONArray -> LuaValue.Str(encoded.toString())
                    null,
                    JSONObject.NULL -> LuaValue.Str("null")
                    else -> LuaValue.Str(JSONObject.quote(encoded.toString()))
                }
            }
            "json_decode" -> {
                val raw = map["text"].asStrOrNull()?.trim() ?: return LuaValue.Nil
                if (raw.length > URI_BYTES_MAX) return LuaValue.Nil
                val parsed =
                    runCatching {
                            when {
                                raw.startsWith("{") -> JSONObject(raw)
                                raw.startsWith("[") -> JSONArray(raw)
                                else -> null
                            }
                        }
                        .getOrNull() ?: return LuaValue.Nil
                LuaJson.fromJson(parsed)
            }
            "sleep" -> {
                val ms = (map["ms"].asLongOrNull() ?: 0L).coerceIn(0L, SLEEP_MS_MAX)
                val completed =
                    if (ms > 0L) {
                        runCatching { Thread.sleep(ms) }
                            .onFailure { if (it is InterruptedException) Thread.currentThread().interrupt() }
                            .isSuccess
                    } else {
                        true
                    }
                LuaValue.Bool(completed)
            }
            else -> throw IllegalArgumentException("unknown core method: $method")
        }
    }

    private companion object {
        const val SLEEP_MS_MAX = 10_000L
        const val URI_BYTES_MAX = 512 * 1024
    }
}
