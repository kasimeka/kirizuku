package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.manage.gate.BlockedGates

/** Reversible master gate capability backed by [BlockedGates]. */
class GatesCapability : CapabilityProvider {
    override val capability: Capability = Capability.GATES
    override val sliceName: String = "gates"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        val key = map["gate"].asStrOrNull()?.uppercase() ?: ctx.extensionId.value.uppercase()
        return when (method) {
            "is_on" -> LuaValue.Bool(BlockedGates.isEnabled(key))
            "set_on" -> {
                val on = map["on"].asBoolOrNull() ?: false
                BlockedGates.setEnabled(key, on)
                LuaValue.Bool(on)
            }
            else -> throw IllegalArgumentException("unknown gates method: $method")
        }
    }
}
