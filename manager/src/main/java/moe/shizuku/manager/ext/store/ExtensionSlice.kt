package moe.shizuku.manager.ext.store

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.ext.ui.LuaExtensionScreen
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.manage.LabSwitch

/** Host-side metadata for one installed Lua extension shown in Toolbox. */
class ExtensionToolboxItem(val extension: InstalledExtension) {
    val route: String = "ext:${extension.manifest.id.value}"
    val title: String = extension.manifest.name
    val icon = IconRegistry.resolve(extension.manifest.icon)

    fun isSupported(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < extension.manifest.minSdk) return false
        if (!extension.manifest.hooks.isSupported) return true
        return when (val res = ExtensionHost.callHook(extension, "is_supported")) {
            is LuaResult.Ok -> res.value.asBoolOrNull() ?: true
            is LuaResult.Err -> false
        }
    }

    fun isActive(): Boolean {
        if (!extension.manifest.hooks.isActive) return false
        return when (val res = ExtensionHost.callHook(extension, "is_active")) {
            is LuaResult.Ok -> res.value.asBoolOrNull() == true
            is LuaResult.Err -> false
        }
    }

    @Composable
    fun Screen(onBack: () -> Unit) {
        val session =
            remember(extension.manifest.id) {
                ExtensionHost.createSession(extension).also(ExtensionSession::start)
            }
        DisposableEffect(session) {
            onDispose { session.close() }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            session.dispatchResume()
        }
        val state by session.state.collectAsState()
        LuaExtensionScreen(
            title = title,
            state = state,
            onBack = onBack,
            onClick = session::dispatchClick,
            onLongClick = { id ->
                session.dispatch(LuaValue.map("type" to LuaValue.of("long_click"), "id" to LuaValue.of(id)))
            },
            onChange = session::dispatchChange,
        )
    }
}

/** [LabSwitch] adapter delegating Quick Settings tile & widget calls to an extension's Lua hooks. */
class ExtensionLabSwitch(
    private val extension: InstalledExtension,
    override val name: String,
    override val label: Int,
) : LabSwitch {
    override val image = IconRegistry.resolve(extension.manifest.icon)

    override fun isOn(): Boolean? =
        when (val res = ExtensionHost.callHook(extension, "switch_is_on")) {
            is LuaResult.Ok -> res.value.asBoolOrNull()
            is LuaResult.Err -> null
        }

    override fun apply(context: Context, on: Boolean): Boolean? =
        when (val res = ExtensionHost.callHook(extension, "switch_apply", LuaValue.Bool(on))) {
            is LuaResult.Ok -> res.value.asBoolOrNull()
            is LuaResult.Err -> null
        }
}
