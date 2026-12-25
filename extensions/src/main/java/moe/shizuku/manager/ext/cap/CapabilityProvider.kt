package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue

data class CallContext(
    val extensionId: ExtensionId,
    val granted: Set<Capability>,
)

interface CapabilityProvider {
    /** `null` marks the always-available `core` slice. */
    val capability: Capability?
    val sliceName: String

    fun requiresRuntimeGrant(method: String): Boolean =
        capability != null && capability?.risk != RiskLevel.STANDARD

    fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue
}
