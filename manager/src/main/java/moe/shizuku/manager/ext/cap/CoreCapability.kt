package moe.shizuku.manager.ext.cap

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asDoubleOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asLongOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

/** Always-available non-privileged helpers exposed under the `core` slice. */
class CoreCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability? = null
    override val sliceName: String = "core"

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "toast" -> {
                val msg = map["message"].asStrOrNull().orEmpty()
                mainHandler.post { Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show() }
                LuaValue.Nil
            }
            "snackbar" -> {
                val msg = map["message"].asStrOrNull().orEmpty()
                mainHandler.post { Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show() }
                LuaValue.Nil
            }
            "i18n" -> {
                val key = map["key"].asStrOrNull().orEmpty()
                val args =
                    map["args"].asArrayOrNull().orEmpty().mapNotNull { value ->
                        when (value) {
                            is LuaValue.Str -> value.value
                            is LuaValue.IntVal -> value.value
                            is LuaValue.DoubleVal -> value.value
                            is LuaValue.Bool -> value.value
                            LuaValue.Nil,
                            is LuaValue.Bytes,
                            is LuaValue.Array,
                            is LuaValue.MapVal -> null
                        }
                    }
                LuaValue.Str(ExtensionStrings.resolve(context, key, args))
            }
            "i18n_plural" -> {
                val key = map["key"].asStrOrNull().orEmpty()
                val count = map["count"].asIntOrNull() ?: 0
                val args =
                    map["args"].asArrayOrNull().orEmpty().mapNotNull { value ->
                        when (value) {
                            is LuaValue.Str -> value.value
                            is LuaValue.IntVal -> value.value
                            is LuaValue.DoubleVal -> value.value
                            is LuaValue.Bool -> value.value
                            LuaValue.Nil,
                            is LuaValue.Bytes,
                            is LuaValue.Array,
                            is LuaValue.MapVal -> null
                        }
                    }
                LuaValue.Str(ExtensionStrings.resolvePlural(context, key, count, args))
            }
            "shizuku_status" -> {
                ShizukuStateMachine.update()
                val running = ShizukuStateMachine.isRunning()
                val uid = if (running) runCatching { Shizuku.requireServer().uid }.getOrDefault(-1) else -1
                LuaValue.map("running" to LuaValue.Bool(running), "uid" to LuaValue.of(uid))
            }
            "device_info" ->
                LuaValue.map(
                    "sdk" to LuaValue.of(Build.VERSION.SDK_INT),
                    "model" to LuaValue.of(Build.MODEL.orEmpty()),
                    "manufacturer" to LuaValue.of(Build.MANUFACTURER.orEmpty()),
                    "watch" to LuaValue.Bool(EnvironmentUtils.isWatch()),
                    "tv" to LuaValue.Bool(EnvironmentUtils.isTelevision()),
                )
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
            "sleep" -> {
                val ms = (map["ms"].asLongOrNull() ?: 0L).coerceIn(0L, MAX_SLEEP_MS)
                if (ms > 0L) {
                    try {
                        Thread.sleep(ms)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return LuaValue.Bool(false)
                    }
                }
                LuaValue.Bool(true)
            }
            "now_ms" -> LuaValue.of(System.currentTimeMillis())
            else -> throw IllegalArgumentException("unknown core method: $method")
        }
    }

    private companion object {
        const val MAX_SLEEP_MS = 10_000L
    }
}
