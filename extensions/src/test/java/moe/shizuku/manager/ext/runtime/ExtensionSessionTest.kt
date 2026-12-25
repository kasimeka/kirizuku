package moe.shizuku.manager.ext.runtime

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionSessionTest {

    private fun prelude(): String = File("src/main/assets/extensions/_prelude.lua").readText()

    private fun manifest(caps: Set<Capability> = setOf(Capability.PREFS)): ExtensionManifest =
        ExtensionManifest(
            id = ExtensionId.parse("session_test")!!,
            name = "Session Test",
            version = "1.0.0",
            description = "",
            icon = "outlined.widgets",
            api = 1,
            minSdk = 24,
            entry = "init.lua",
            capabilities = caps,
            hooks = ExtensionHooks(),
        )

    @Test
    fun `mounts view dispatches click and resumes async coroutine job`() {
        val registry =
            CapabilityRegistry(
                listOf(
                    object : CapabilityProvider {
                        override val capability: Capability = Capability.PREFS
                        override val sliceName: String = "prefs"

                        override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue =
                            LuaValue.Bool(true)
                    }
                )
            )
        val entry =
            """
            local ui = kiri.ui
            return {
              init = function()
                return { text = "initial" }
              end,
              update = function(state, event)
                if event.type == "click" and event.id == "load" then
                  state.text = "loading"
                  kiri.spawn(function()
                    local v = kiri.await("prefs", "get_bool", { key = "k" })
                    local s = kiri.state()
                    s.text = v and "loaded-async" or "false"
                    kiri.commit(s)
                  end)
                end
                return state
              end,
              view = function(state)
                return ui.screen({
                  top_bar = ui.top_bar({ title = "Demo" }),
                  body = ui.text({ text = state.text }),
                })
              end,
            }
            """.trimIndent()

        val initialReady = CountDownLatch(1)
        val asyncReady = CountDownLatch(1)
        var latestText = ""
        val observerScope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest(), prelude(), entry, { null }, registry).use { session ->
                observerScope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            val txt = (st.screen.body as? UiNode.TextBlock)?.text.orEmpty()
                            latestText = txt
                            if (txt == "initial") initialReady.countDown()
                            if (txt == "loaded-async") asyncReady.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("initial view timed out", initialReady.await(5, TimeUnit.SECONDS))
                session.dispatchClick("load")
                assertTrue("async coroutine view timed out (last=$latestText)", asyncReady.await(5, TimeUnit.SECONDS))
                assertEquals("loaded-async", latestText)
            }
        } finally {
            observerScope.cancel()
        }
    }

    @Test
    fun `isolates capability denial as Failed state`() {
        val registry =
            CapabilityRegistry(
                listOf(
                    object : CapabilityProvider {
                        override val capability: Capability = Capability.SHELL
                        override val sliceName: String = "shell"

                        override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue = LuaValue.Nil
                    }
                )
            )
        val entry =
            """
            return {
              init = function()
                kiri.call("shell", "exec", { cmd = "id" })
                return {}
              end,
              view = function() return kiri.ui.screen({}) end,
            }
            """.trimIndent()
        val failed = CountDownLatch(1)
        var msg = ""
        val observerScope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest(emptySet()), prelude(), entry, { null }, registry).use { session ->
                observerScope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Failed) {
                            msg = st.message
                            failed.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("expected Failed state", failed.await(5, TimeUnit.SECONDS))
                assertTrue("expected capability message, got: $msg", msg.contains("lacks capability"))
            }
        } finally {
            observerScope.cancel()
        }
    }
}
