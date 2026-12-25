package moe.shizuku.manager.ext.cap

import android.content.Context
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Capability provider for `ringer` (lock ringer mode while keyguard is up, Android 15+). */
class RingerLockCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.RINGER
    override val sliceName: String = "ringer"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("status", "is_supported", "is_active")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "status" -> {
                ShizukuStateMachine.update()
                LuaValue.map(
                    "supported" to LuaValue.Bool(RingerLock.isSupported()),
                    "enabled" to LuaValue.Bool(RingerLock.isEnabled()),
                    "locked" to LuaValue.Bool(RingerLock.locked(context)),
                    "current_mode" to LuaValue.Str(RingerLock.modeName(RingerLock.currentMode(context)) ?: "UNKNOWN"),
                    "held_mode" to LuaValue.Str(RingerLock.modeName(ShizukuSettings.getRingerLockMode()) ?: "NONE"),
                    "shizuku_running" to LuaValue.Bool(ShizukuStateMachine.isRunning()),
                )
            }
            "set_enabled" -> {
                val enabled = m["enabled"].asBoolOrNull() == true
                RingerLock.setEnabled(context.applicationContext, enabled)
                LuaValue.Bool(RingerLock.isEnabled())
            }
            "is_supported" -> LuaValue.Bool(RingerLock.isSupported())
            "is_active" -> LuaValue.Bool(RingerLock.hasWorkToDo())
            else -> throw IllegalArgumentException("unknown ringer method: $method")
        }
    }
}
