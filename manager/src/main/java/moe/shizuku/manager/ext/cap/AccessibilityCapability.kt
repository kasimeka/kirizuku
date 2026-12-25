package moe.shizuku.manager.ext.cap

import android.content.Context
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.accessibility.AccessibilitySettings
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `accessibility` (list/toggle services + keep-alive pinning). */
class AccessibilityCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.ACCESSIBILITY
    override val sliceName: String = "accessibility"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("list_services", "is_active")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val app = context.applicationContext
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "list_services" -> {
                ShizukuStateMachine.update()
                val enabled = AccessibilitySettings.enabled(app)
                val pinned = AccessibilityKeepAlive.pinned(app)
                val services =
                    AccessibilitySettings.installed(app).map { entry ->
                        LuaValue.map(
                            "id" to LuaValue.Str(entry.id),
                            "label" to LuaValue.Str(entry.label),
                            "app_label" to LuaValue.Str(entry.appLabel),
                            "package_name" to LuaValue.Str(entry.packageName),
                            "enabled" to LuaValue.Bool(entry.id in enabled),
                            "pinned" to LuaValue.Bool(entry.id in pinned),
                        )
                    }
                LuaValue.map(
                    "keep_alive" to LuaValue.Bool(AccessibilityKeepAlive.isEnabled(app)),
                    "auto_boot" to LuaValue.Bool(AccessibilityKeepAlive.isAutoBoot(app)),
                    "running" to LuaValue.Bool(ShizukuStateMachine.isRunning()),
                    "services" to LuaValue.Array(services),
                )
            }
            "set_enabled" -> {
                val id = m["id"].asStrOrNull() ?: return LuaValue.Bool(false)
                val enabled = m["enabled"].asBoolOrNull() == true
                val ok = AccessibilitySettings.setEnabled(app, id, enabled)
                if (ok && AccessibilityKeepAlive.isEnabled(app)) {
                    if (enabled) AccessibilityKeepAlive.pin(app, id) else AccessibilityKeepAlive.unpin(app, id)
                    AccessibilityKeepAliveService.refresh(app)
                }
                LuaValue.Bool(ok)
            }
            "set_keep_alive" -> {
                val enabled = m["enabled"].asBoolOrNull() == true
                AccessibilityKeepAlive.setEnabled(app, enabled)
                if (enabled) {
                    AccessibilityKeepAlive.pinAll(app, AccessibilitySettings.enabled(app))
                } else {
                    AccessibilityKeepAlive.clearPinned(app)
                }
                AccessibilityKeepAliveService.refresh(app)
                LuaValue.Bool(AccessibilityKeepAlive.isEnabled(app))
            }
            "set_auto_boot" -> {
                val enabled = m["enabled"].asBoolOrNull() == true
                AccessibilityKeepAlive.setAutoBoot(app, enabled)
                LuaValue.Bool(AccessibilityKeepAlive.isAutoBoot(app))
            }
            "is_active" ->
                LuaValue.Bool(
                    AccessibilityKeepAlive.isEnabled(app) && AccessibilityKeepAlive.pinned(app).isNotEmpty()
                )
            else -> throw IllegalArgumentException("unknown accessibility method: $method")
        }
    }
}
