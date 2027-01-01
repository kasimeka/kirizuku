package moe.shizuku.manager.utils

import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiException
import moe.shizuku.manager.ext.api.ApiNamespace
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.api.atItsLevel
import moe.shizuku.manager.ext.api.blocking
import moe.shizuku.manager.ext.api.refuse
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Test

class WithoutRootTest {
    @Test
    fun `it holds for the work, and not for what the thread does next`() {
        assertEquals(listOf(true, false, true), WithoutRoot.hold(true) { around { WithoutRoot.hold(false, it) } })
        assertEquals(false, WithoutRoot.holds)
    }

    private fun around(inner: (() -> Boolean) -> Boolean) =
        listOf(WithoutRoot.holds, inner { WithoutRoot.holds }, WithoutRoot.holds)

    @Test
    fun `it goes along to other threads`() {
        val seen = mutableListOf<Boolean>()
        val work = WithoutRoot.hold(true) { WithoutRoot.carried { seen += WithoutRoot.holds } }
        thread { work() }.join()
        WithoutRoot.hold(true) {
            blocking { withContext(Dispatchers.IO) { seen += WithoutRoot.holds } }
        }
        assertEquals(listOf(true, true), seen)
    }

    @Test
    fun `a command asks who it is only where root was not allowed`() {
        assertEquals("ls", WithoutRoot.command("ls"))
        assertEquals(
            "if [ \"$(id -u)\" = 0 ]; then exit 1; fi\nls",
            WithoutRoot.hold(true) { WithoutRoot.command("ls") },
        )
    }

    @Test
    fun `an extension's call is held to the level it was allowed for`() {
        val seen = mutableListOf<Boolean>()
        val namespace: ApiNamespace =
            apiNamespace("power") {
                    on("screen_off") {
                        seen += WithoutRoot.holds
                        LuaValue.Nil
                    }
                }
                .atItsLevel()
        val registry = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(namespace))
        val id = checkNotNull(ExtensionId.parse("demo"))
        PermissionLevel.entries.forEach { level ->
            val call = CallContext(id, setOf(Capability.POWER_ACTIONS), level = level)
            val _ = registry.invokeApi(call, "power.screen_off", LuaValue.map())
        }
        assertEquals(listOf(true, false), seen)
    }

    @Test
    fun `what an extension may not do now is refused before the user is asked`() {
        val namespace =
            apiNamespace("power") {
                    onChecked("reset_cpu", { refuse(ApiErrorCode.UNAVAILABLE, "no root") }) { LuaValue.Nil }
                }
                .atItsLevel()
        val registry = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(namespace))
        val call = CallContext(checkNotNull(ExtensionId.parse("demo")), setOf(Capability.POWER_CONTROL))
        val refused = runCatching { registry.prompts(call, "power.reset_cpu", LuaValue.map()) }.exceptionOrNull()
        assertEquals(ApiErrorCode.UNAVAILABLE, (refused as? ApiException)?.code)
    }
}
