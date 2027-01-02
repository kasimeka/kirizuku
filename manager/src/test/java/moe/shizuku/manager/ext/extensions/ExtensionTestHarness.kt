package moe.shizuku.manager.ext.extensions

import java.io.File
import moe.shizuku.manager.ext.api.ApiArgs
import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.ApiMethod
import moe.shizuku.manager.ext.api.ApiNamespace
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull

/** Shared hermetic loader and capability stubs for Lua extension tests. */
internal object ExtensionTestHarness {
    val filesExtension: File = File(checkNotNull(System.getProperty("kirizuku.filesExtension")))
    val appManagerExtension: File = File(checkNotNull(System.getProperty("kirizuku.appManagerExtension")))
    val privacyManagerExtension: File = File(checkNotNull(System.getProperty("kirizuku.privacyManagerExtension")))
    private val ownRepository =
        mapOf(
            "files" to filesExtension,
            "app-manager" to appManagerExtension,
            "privacy-manager" to privacyManagerExtension,
        )

    /** The source of the built-in extension [id]. */
    fun extensionDir(id: String): File = ownRepository[id] ?: File("src/main/assets/extensions/$id")

    val prelude: String by lazy { loadBundledAsset("_prelude.lua") }

    val testLib: String by lazy { loadBundledAsset("_test.lua") }

    private fun loadBundledAsset(name: String): String {
        val resource = javaClass.classLoader?.getResourceAsStream("extensions/$name")
        if (resource != null) {
            return resource.bufferedReader().use { it.readText() }
        }
        val candidates =
            listOf(
                File("../../kirizuku-extensions-api/extensions/src/main/assets/extensions/$name"),
                File("../.gradle/git-deps/kirizuku-extensions-api/extensions/src/main/assets/extensions/$name"),
            )
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("Could not locate $name")
    }

    fun loadManifest(id: String): ExtensionManifest = loadManifest(extensionDir(id))

    fun loadManifest(directory: File): ExtensionManifest =
        (ManifestLoader.load(File(directory, "manifest.lua").readText()) as ManifestResult.Ok).manifest

    fun loadEntry(id: String): String = File(extensionDir(id), "init.lua").readText()

    fun moduleLoader(id: String): (String) -> String? = { mod ->
        val file = File(extensionDir(id), "${mod.replace('.', '/')}.lua")
        if (file.isFile) file.readText() else null
    }

    /** Every function of `kiri.<name>`, answered by [handler] with its value, which stays as it is. */
    fun fakeApi(name: String, handler: (String, ApiArgs) -> LuaValue): ApiNamespace =
        apiNamespace(name) {
            ApiContract.methods.values
                .filter { it.namespace == name }
                .forEach { method ->
                    if (method.isFollowed) {
                        onFollowed(method.name, { Followed.Changing(Changes()) { true } }) {
                            handler(method.name, args)
                        }
                    } else if (method.needs == ApiMethod.Needs.BY_ARGUMENTS) {
                        onNeeding(method.name, { setOf(method.capability) }) { handler(method.name, args) }
                    } else {
                        on(method.name) { handler(method.name, args) }
                    }
                }
        }

    fun page(vararg items: LuaValue): LuaValue =
        LuaValue.map("items" to LuaValue.array(*items), "offset" to LuaValue.of(0), "total" to LuaValue.of(items.size))

    fun coreFunctions(running: Boolean = true, uid: Int = 2000) = CoreFunctions { _, method, args ->
        when (method) {
            "shizuku_status" -> LuaValue.map("running" to LuaValue.Bool(running), "uid" to LuaValue.of(uid))
            "languages" -> LuaValue.array(LuaValue.of("en"))
            "plural_form" -> LuaValue.of(if (args.asMapOrNull()?.get("count").asIntOrNull() == 1) "one" else "other")
            "clipboard_copy" -> LuaValue.Bool(true)
            else -> LuaValue.Nil
        }
    }
}
