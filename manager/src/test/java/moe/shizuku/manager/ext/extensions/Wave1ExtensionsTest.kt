package moe.shizuku.manager.ext.extensions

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
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic end-to-end tests running the 4 built-in Wave 1 Lua extensions on real Lua 5.4.9. */
class Wave1ExtensionsTest {

    private val extRoot = File("src/main/assets/extensions")
    private val prelude: String = File("../extensions/src/main/assets/extensions/_prelude.lua").readText()

    private fun loadManifest(id: String) =
        (ManifestLoader.load(File(extRoot, "$id/manifest.lua").readText()) as ManifestResult.Ok).manifest

    private fun loadEntry(id: String): String = File(extRoot, "$id/init.lua").readText()

    private fun fakeProvider(
        cap: Capability?,
        slice: String,
        handler: (String, LuaValue) -> LuaValue,
    ): CapabilityProvider =
        object : CapabilityProvider {
            override val capability: Capability? = cap
            override val sliceName: String = slice

            override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue = handler(method, args)
        }

    @Test
    fun `power extension confirms reboot and triggers screen_off immediately`() {
        val calls = mutableListOf<String>()
        val rebootCalled = CountDownLatch(1)
        val screenOffCalled = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    fakeProvider(null, "core") { method, _ ->
                        if (method == "shizuku_status") LuaValue.map("running" to LuaValue.Bool(true), "uid" to LuaValue.of(2000))
                        else LuaValue.Nil
                    },
                    fakeProvider(Capability.POWER_ACTIONS, "power.actions") { method, args ->
                        val entry = "$method:${args.asMapOrNull()?.get("mode").asStrOrNull().orEmpty()}"
                        calls.add(entry)
                        if (entry == "reboot:recovery") rebootCalled.countDown()
                        if (entry == "screen_off:") screenOffCalled.countDown()
                        LuaValue.Bool(true)
                    },
                )
            )
        val ready = CountDownLatch(1)
        val confirmShown = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("power"), prelude, loadEntry("power"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            ready.countDown()
                            if (st.screen.dialog is UiDialog.Confirm) {
                                confirmShown.countDown()
                            }
                        }
                    }
                }
                session.start()
                assertTrue("expected ready screen", ready.await(3, TimeUnit.SECONDS))
                session.dispatchClick("recovery")
                assertTrue("expected confirm dialog", confirmShown.await(3, TimeUnit.SECONDS))
                session.dispatchClick("confirm:confirm")
                assertTrue("expected reboot:recovery in $calls", rebootCalled.await(3, TimeUnit.SECONDS))
                session.dispatchClick("screen_off")
                assertTrue("expected screen_off in $calls", screenOffCalled.await(3, TimeUnit.SECONDS))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `quicktiles extension loads tiles and toggles component state`() {
        val toggled = mutableListOf<String>()
        val toggledLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    fakeProvider(Capability.QUICKTILES, "quicktiles") { method, args ->
                        if (method == "list_app_tiles") {
                            LuaValue.array(
                                LuaValue.map(
                                    "component" to LuaValue.of("moe.shizuku.privileged.api/.FirewallTileService"),
                                    "label" to LuaValue.of("Firewall"),
                                    "icon_drawable" to LuaValue.of("ic_tile_firewall"),
                                    "enabled" to LuaValue.Bool(true),
                                )
                            )
                        } else {
                            toggled.add(args.asMapOrNull()?.get("component").asStrOrNull().orEmpty())
                            toggledLatch.countDown()
                            LuaValue.Bool(true)
                        }
                    }
                )
            )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("quicktiles"), prelude, loadEntry("quicktiles"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready && st.screen.body is UiNode.ListContainer) {
                            loaded.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("expected tile list", loaded.await(3, TimeUnit.SECONDS))
                session.dispatchChange("tile:moe.shizuku.privileged.api/.FirewallTileService", LuaValue.Bool(false))
                assertTrue("expected tile toggle", toggledLatch.await(3, TimeUnit.SECONDS))
                assertEquals(listOf("moe.shizuku.privileged.api/.FirewallTileService"), toggled)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `display extension parses readings and applies valid density`() {
        val applied = mutableListOf<String>()
        val appliedLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    fakeProvider(null, "core") { method, _ ->
                        if (method == "shizuku_status") LuaValue.map("running" to LuaValue.Bool(true), "uid" to LuaValue.of(2000))
                        else LuaValue.Nil
                    },
                    fakeProvider(Capability.DISPLAY, "display") { method, args ->
                        if (method == "read") {
                            LuaValue.map(
                                "running" to LuaValue.Bool(true),
                                "size" to LuaValue.of("1080x2400"),
                                "density" to LuaValue.of("420"),
                                "min_hz" to LuaValue.of("60"),
                                "max_hz" to LuaValue.of("120"),
                                "modes" to LuaValue.array(LuaValue.of(60), LuaValue.of(120)),
                            )
                        } else {
                            applied.add("$method:${args.asMapOrNull()?.get("density")}")
                            if (method == "set_density") appliedLatch.countDown()
                            LuaValue.Bool(true)
                        }
                    },
                )
            )
        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("display"), prelude, loadEntry("display"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready && st.screen.topBar?.title == "Display") {
                            ready.countDown()
                        }
                    }
                }
                session.start()
                assertTrue(ready.await(3, TimeUnit.SECONDS))
                session.dispatchChange("density_field", LuaValue.of("380"))
                session.dispatchClick("density_apply")
                assertTrue("expected set_density in $applied", appliedLatch.await(3, TimeUnit.SECONDS))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `firewall extension supports headless hooks and screen UI`() {
        val registry =
            CapabilityRegistry(
                listOf(
                    fakeProvider(Capability.FIREWALL, "firewall") { method, _ ->
                        when (method) {
                            "is_supported" -> LuaValue.Bool(true)
                            "is_active" -> LuaValue.Bool(true)
                            "is_chain_on" -> LuaValue.Bool(true)
                            "set_chain_on" -> LuaValue.Bool(false)
                            "read_state" ->
                                LuaValue.map(
                                    "gate_on" to LuaValue.Bool(true),
                                    "mobile_only_supported" to LuaValue.Bool(true),
                                    "blocked" to LuaValue.array(LuaValue.map("user_id" to LuaValue.of(0), "package_name" to LuaValue.of("com.blocked"))),
                                    "mobile_only" to LuaValue.array(),
                                )
                            else -> LuaValue.Bool(true)
                        }
                    },
                    fakeProvider(Capability.APPS_READ, "apps.read") { _, _ ->
                        LuaValue.array(
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.blocked"),
                                "user_id" to LuaValue.of(0),
                                "own_user" to LuaValue.Bool(true),
                                "label" to LuaValue.of("Blocked App"),
                                "system" to LuaValue.Bool(false),
                                "disabled" to LuaValue.Bool(false),
                                "has_launcher" to LuaValue.Bool(true),
                            )
                        )
                    },
                    fakeProvider(Capability.PINS, "pins") { _, _ -> LuaValue.array() },
                    fakeProvider(Capability.PREFS, "prefs") { _, _ -> LuaValue.Bool(true) },
                )
            )
        val runner = ExtensionHeadlessRunner(prelude, registry)
        val manifest = loadManifest("firewall")
        val entry = loadEntry("firewall")

        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "is_supported"))
        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "is_active"))
        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "switch_is_on"))
        assertEquals(LuaResult.Ok(LuaValue.Bool(false)), runner.callHook(manifest, entry, "switch_apply", LuaValue.Bool(false)))

        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready && st.screen.topBar?.displayMenu != null && st.screen.body is UiNode.ListContainer) {
                            assertNotNull(st.screen.topBar?.filterButton)
                            loaded.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("expected firewall screen ready", loaded.await(3, TimeUnit.SECONDS))
            }
        } finally {
            scope.cancel()
        }
    }
}
