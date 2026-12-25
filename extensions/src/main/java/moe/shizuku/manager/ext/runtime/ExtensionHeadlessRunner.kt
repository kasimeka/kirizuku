package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Runs short-lived headless extension hooks (`is_supported`, `is_active`, `switch_*`, `on_server_start`). */
class ExtensionHeadlessRunner(
    private val preludeSource: String,
    private val capabilities: CapabilityRegistry,
    private val permissions: ExtensionPermissions? = null,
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
        val hostCall = LuaVmBoot.hostCall(ctx, capabilities, permissions, moduleLoader)
        LuaVm(limits).use { vm ->
            LuaVmBoot.boot(vm, manifest, preludeSource, entrySource, hostCall)?.let { error ->
                return LuaResult.Err(error)
            }
            return vm.call(
                "kiri._hook",
                LuaValue.map("name" to LuaValue.of(hookName), "arg" to arg),
                hostCall,
            )
        }
    }
}
