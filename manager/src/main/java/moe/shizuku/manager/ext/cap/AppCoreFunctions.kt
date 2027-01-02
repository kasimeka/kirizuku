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
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.net.toUri
import java.io.FileNotFoundException
import moe.shizuku.manager.ext.api.ApiArgs
import moe.shizuku.manager.ext.api.ApiCall
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.api.refuse
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asLongOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

class AppCoreFunctions(private val context: Context) : CoreFunctions {
    private val mainHandler = Handler(Looper.getMainLooper())

    /** The last one, which a new one takes the place of. Only touched on the main thread. */
    private var toast: Toast? = null

    private val toasts =
        NewestOnly<String>(::postToMain) { message ->
            toast?.cancel()
            toast = Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).also(Toast::show)
        }

    private val clips =
        NewestOnly<ClipData>(::postToMain) {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(it)
        }

    private fun postToMain(work: () -> Unit) {
        val _ = mainHandler.post(work)
    }

    private fun argsOf(args: LuaValue): ApiArgs =
        ApiArgs.parse(args) ?: refuse(ApiErrorCode.INVALID, "the arguments must be in one table")

    private fun openUri(call: ApiCall): LuaValue {
        val uri = call.pickedUri("uri").toUri()
        val stream = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("the document is gone")
        return record("stream" to call.handOver(stream).lua())
    }

    private fun timeText(atMs: Long): String {
        val date = if (DateUtils.isToday(atMs)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
        return DateUtils.formatDateTime(context, atMs, DateUtils.FORMAT_SHOW_TIME or date)
    }

    private fun readStream(ctx: CallContext, args: ApiArgs): LuaValue {
        val bytesMax = args.intOrNull("bytes_max", 1..PIECE_BYTES_MAX) ?: PIECE_BYTES_DEFAULT
        return ctx.streams.read(args.int("stream", 1..Int.MAX_VALUE), bytesMax)?.let(LuaValue::Bytes) ?: LuaValue.Nil
    }

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "toast" -> {
                toasts.give(map["message"].asStrOrNull().orEmpty())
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
            "time_text" -> timeText(requireNotNull(map["at"].asLongOrNull()) { "time_text needs an 'at'" }).lua()
            "clipboard_copy" -> {
                val text = map["text"].asStrOrNull().orEmpty()
                val sensitive = map["sensitive"].asBoolOrNull() == true
                val clip = ClipData.newPlainText(ctx.extensionId.value, text)
                if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras =
                        PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                }
                clips.give(clip)
                LuaValue.Bool(true)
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
            "open_uri" -> ApiResult.of { openUri(ApiCall(ctx, argsOf(args))) }
            "read_stream" -> ApiResult.of { readStream(ctx, argsOf(args)) }
            "close_stream" -> {
                map["stream"].asIntOrNull()?.let(ctx.streams::take)?.close()
                LuaValue.Nil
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
            else -> throw IllegalArgumentException("unknown core method: $method")
        }
    }

    private companion object {
        const val URI_BYTES_MAX = 512 * 1024
        private const val PIECE_BYTES_DEFAULT = 64 * 1024
        private const val PIECE_BYTES_MAX = 1024 * 1024
    }
}
