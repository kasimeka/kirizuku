package moe.shizuku.manager.ext.api

import android.content.Context
import android.content.ContextWrapper
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.extensions.ExtensionTestHarness
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.assertEquals
import org.junit.Test

class PublicApiHostTest {
    private val app =
        object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this

            override fun getPackageName(): String = "moe.shizuku.manager"
        }

    private val registry = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, publicApi(app))

    @Test
    fun `this app answers every function of the contract`() {
        assertEquals(ApiContract.methods.keys, registry.apiPaths)
    }

    @Test
    fun `only a start from an extension's screen counts as the user's`() {
        val starts = mutableListOf<Boolean>()
        val installer = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(installerApi(app, starts::add)))
        val id = requireNotNull(ExtensionId.parse("demo"))
        listOf(true, false).forEach { hasScreen ->
            val call = CallContext(id, setOf(Capability.INSTALLER), hasScreen = hasScreen)
            val _ = installer.invokeApi(call, "installer.start_server", LuaValue.map())
        }
        assertEquals(listOf(true, false), starts)
    }

    @Test
    fun `a package that nobody gave an extension is not read before the user allows it`() {
        val asked = mutableListOf<CallContext>()
        val installer =
            installerApi(
                app,
                isAllowed = {
                    asked += it
                    false
                },
            )
        val registry = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(installer))
        val call = CallContext(requireNotNull(ExtensionId.parse("demo")), setOf(Capability.INSTALLER))
        val answer = registry.invokeApi(call, "installer.inspect", LuaValue.map("path" to LuaValue.of("/data/a.apk")))
        val error = answer.asMapOrNull()?.get("error").asMapOrNull()
        assertEquals("denied", error?.get("code").asStrOrNull())
        assertEquals(listOf(call), asked)
    }

    private fun luaValues(enum: String): List<String> =
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            val chunks =
                listOf(
                    ExtensionTestHarness.prelude,
                    ApiContract.luaInstall(),
                    "function read() return kiri.$enum.values() end",
                )
            for (chunk in chunks) check(vm.loadChunk("test", chunk) is LuaResult.Ok)
            (vm.call("read") as LuaResult.Ok).value.asArrayOrNull().orEmpty().map { it.asStrOrNull().orEmpty() }
        }

    /** The host names what it takes when it gets something else. */
    private fun checkEnum(enum: String, path: String, field: String, vararg rest: Pair<String, LuaValue>) =
        assertEquals("'$field' must be one of ${luaValues(enum).joinToString()}", refusal(path, field, *rest))

    private fun refusal(path: String, field: String, vararg rest: Pair<String, LuaValue>): String? {
        val everything =
            CallContext(
                requireNotNull(ExtensionId.parse("demo")),
                ApiContract.methods.values.map { it.capability }.toSet(),
            )
        val answer = registry.invokeApi(everything, path, LuaValue.map(*rest, field to "no such value".lua()))
        return answer.asMapOrNull()?.get("error").asMapOrNull()?.get("message").asStrOrNull()
    }

    @Test
    fun `an enum in Lua has the values that the host takes`() {
        val app = "package_name" to "a.b".lua()
        checkEnum("activities.target_kind", "activities.targets", "kind", "action" to "a".lua())
        checkEnum("appops.mode", "appops.set_mode", "mode", app, "op" to "CAMERA".lua())
        val apps = "apps" to LuaValue.Array(listOf(LuaValue.map(app)))
        checkEnum("apps.background_limit", "apps.set_background_limit", "limit", apps)
        checkEnum("apps.freeze_how", "apps.set_frozen", "how", apps, "frozen" to true.lua())
        checkEnum("display.override", "display.reset", "override")
        checkEnum("files.sort", "files.list", "sort", "path" to "/".lua())
        checkEnum("files.order", "files.list", "order", "path" to "/".lua())
        checkEnum("files.conflict_action", "files.resolve", "action")
        checkEnum("files.conflict_scope", "files.resolve", "scope", "action" to "skip".lua())
        checkEnum("files.operation", "files.start", "op")
        checkEnum("monet.style", "monet.apply_preset", "style", "hex" to "3F51B5".lua())
        checkEnum("power.reboot_mode", "power.reboot", "mode")
        checkEnum("rotation.mode", "rotation.set_mode", "mode", app)
        checkEnum("thermal.mode", "thermal.set_mode", "mode")
        checkEnum("wifi.security", "wifi.connect", "security", "ssid" to "home".lua())
        val events = luaValues("shortcuts.event")
        assertEquals(
            "'events' must be 1 to ${events.size} of ${events.joinToString()}",
            refusal("shortcuts.set", "events"),
        )
    }
}
