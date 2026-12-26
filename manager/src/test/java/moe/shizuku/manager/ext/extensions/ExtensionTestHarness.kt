package moe.shizuku.manager.ext.extensions

import java.io.File
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Shared hermetic loader and capability stubs for Lua extension tests. */
internal object ExtensionTestHarness {
    val extRoot: File = File("src/main/assets/extensions")

    val prelude: String by lazy { loadBundledAsset("_prelude.lua") }

    val testLib: String by lazy { loadBundledAsset("_test.lua") }

    private fun loadBundledAsset(name: String): String {
        val resource = javaClass.classLoader?.getResourceAsStream("extensions/$name")
        if (resource != null) {
            return resource.bufferedReader().use { it.readText() }
        }
        val candidates =
            listOf(
                File("../.gradle/git-deps/kirizuku-extensions-api/extensions/src/main/assets/extensions/$name"),
                File("../../kirizuku-extensions-api/extensions/src/main/assets/extensions/$name"),
            )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Could not locate $name")
    }

    fun loadManifest(id: String): ExtensionManifest =
        (ManifestLoader.load(File(extRoot, "$id/manifest.lua").readText()) as ManifestResult.Ok).manifest

    fun loadEntry(id: String): String = File(extRoot, "$id/init.lua").readText()

    fun moduleLoader(id: String): (String) -> String? = { mod ->
        val file = File(extRoot, "$id/${mod.replace('.', '/')}.lua")
        if (file.isFile) file.readText() else null
    }

    fun fakeProvider(
        cap: Capability?,
        slice: String,
        handler: (String, LuaValue) -> LuaValue,
    ): CapabilityProvider =
        object : CapabilityProvider {
            override val capability: Capability? = cap
            override val sliceName: String = slice

            override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue = handler(method, args)
        }

    fun coreProvider(running: Boolean = true): CapabilityProvider =
        fakeProvider(null, "core") { method, args ->
            when (method) {
                "shizuku_status" -> LuaValue.map("running" to LuaValue.Bool(running), "uid" to LuaValue.of(2000))
                "i18n",
                "i18n_plural" -> LuaValue.Str(args.asMapOrNull()?.get("key").asStrOrNull().orEmpty())
                "clipboard_copy" -> LuaValue.Bool(true)
                "clipboard_read" -> LuaValue.Nil
                "sleep" -> LuaValue.Bool(false)
                else -> LuaValue.Nil
            }
        }
}
