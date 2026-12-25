package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Runs short-lived headless extension hooks (`is_supported`, `is_active`, `switch_*`) off the main thread. */
class ExtensionHeadlessRunner(
    private val preludeSource: String,
    private val capabilities: CapabilityRegistry,
) {
    fun callHook(
        manifest: ExtensionManifest,
        entrySource: String,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        moduleLoader: (String) -> String? = { null },
        limits: VmLimits = VmLimits.HEADLESS,
    ): LuaResult<LuaValue> {
        val ctx = CallContext(extensionId = manifest.id, granted = manifest.capabilities)
        val hostCall: (String, String, LuaValue) -> LuaValue = { slice, method, args ->
            if (slice == "_require" && method == "load") {
                val name = args.asStrOrNull() ?: throw IllegalArgumentException("require expects a string")
                val source = moduleLoader(name) ?: throw IllegalArgumentException("module not found: $name")
                LuaValue.Str(source)
            } else {
                capabilities.invoke(ctx, slice, method, args)
            }
        }
        LuaVm(limits).use { vm ->
            when (val prelude = vm.loadChunk("_prelude.lua", preludeSource)) {
                is LuaResult.Err -> return prelude
                is LuaResult.Ok -> Unit
            }
            val wrapper = "function __kiri_boot()\n  kiri._register((function()\n$entrySource\nend)())\nend"
            when (val entry = vm.loadChunk(manifest.entry, wrapper)) {
                is LuaResult.Err -> return entry
                is LuaResult.Ok -> Unit
            }
            when (val booted = vm.call("__kiri_boot", hostCall = hostCall)) {
                is LuaResult.Err -> return booted
                is LuaResult.Ok -> Unit
            }
            return vm.call(
                "kiri._hook",
                LuaValue.map("name" to LuaValue.of(hookName), "arg" to arg),
                hostCall,
            )
        }
    }
}
