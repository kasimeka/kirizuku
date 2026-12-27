package moe.shizuku.manager.ext.api

import android.content.ClipboardManager
import android.content.Context
import androidx.core.content.getSystemService
import moe.shizuku.manager.ext.vm.LuaValue

internal fun clipboardApi(app: Context): ApiNamespace =
    apiNamespace("clipboard") {
        on("read") {
            val clip = app.getSystemService<ClipboardManager>()?.primaryClip
            clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()?.lua() ?: LuaValue.Nil
        }
    }
