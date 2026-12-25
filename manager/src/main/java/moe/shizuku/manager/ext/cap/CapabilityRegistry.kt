package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue

/** Enforces capability grants on every host call crossing the Lua boundary. */
class CapabilityRegistry(providers: List<CapabilityProvider>) {
    private val bySlice: Map<String, CapabilityProvider> = providers.associateBy { it.sliceName }

    fun invoke(ctx: CallContext, slice: String, method: String, args: LuaValue): LuaValue {
        val provider =
            bySlice[slice] ?: throw SecurityException("unknown capability slice: $slice")
        val required = provider.capability
        if (required != null && required !in ctx.granted) {
            throw SecurityException("extension '${ctx.extensionId}' lacks capability '${required.id}'")
        }
        return provider.invoke(ctx, method, args)
    }

    fun providerFor(slice: String): CapabilityProvider? = bySlice[slice]

    fun sliceNames(): Set<String> = bySlice.keys
}
