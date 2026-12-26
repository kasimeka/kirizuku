package moe.shizuku.manager.ext.extensions

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.api.ApiArgs
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hermetic end-to-end tests running the system-control Lua extensions (`power`, `quicktiles`, `display`, `firewall`).
 */
class SystemControlsExtensionsTest {

    private val prelude
        get() = ExtensionTestHarness.prelude

    private fun loadManifest(id: String) = ExtensionTestHarness.loadManifest(id)

    private fun loadEntry(id: String) = ExtensionTestHarness.loadEntry(id)

    private fun moduleLoader(id: String) = ExtensionTestHarness.moduleLoader(id)

    private fun fakeApi(name: String, handler: (String, ApiArgs) -> LuaValue) =
        ExtensionTestHarness.fakeApi(name, handler)

    private fun page(vararg items: LuaValue) = ExtensionTestHarness.page(*items)

    @Test
    fun `power extension confirms reboot and triggers screen_off immediately`() {
        val calls = mutableListOf<String>()
        val rebootCalled = CountDownLatch(1)
        val screenOffCalled = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                ExtensionTestHarness.coreFunctions(),
                listOf(
                    fakeApi("power") { method, args ->
                        val entry = "$method:${args.textOrNull("mode").orEmpty()}"
                        calls.add(entry)
                        if (entry == "reboot:recovery") rebootCalled.countDown()
                        if (entry == "screen_off:") screenOffCalled.countDown()
                        LuaValue.Bool(true)
                    }
                ),
            )
        val ready = CountDownLatch(1)
        val confirmShown = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("power"), prelude, loadEntry("power"), moduleLoader("power"), registry).use {
                session ->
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
                ExtensionTestHarness.coreFunctions(),
                listOf(
                    fakeApi("quick_tiles") { method, args ->
                        if (method == "list") {
                            LuaValue.array(
                                LuaValue.map(
                                    "component" to LuaValue.of("moe.shizuku.privileged.api/.FirewallTileService"),
                                    "label" to LuaValue.of("Firewall"),
                                    "icon_drawable" to LuaValue.of("ic_tile_firewall"),
                                    "enabled" to LuaValue.Bool(true),
                                )
                            )
                        } else {
                            toggled.add(args.text("component"))
                            toggledLatch.countDown()
                            LuaValue.Bool(true)
                        }
                    }
                ),
            )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("quicktiles"),
                    prelude,
                    loadEntry("quicktiles"),
                    moduleLoader("quicktiles"),
                    registry,
                )
                .use { session ->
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
                ExtensionTestHarness.coreFunctions(),
                listOf(
                    fakeApi("display") { method, args ->
                        if (method == "status") {
                            LuaValue.map(
                                "size" to LuaValue.map("width" to LuaValue.of(1080), "height" to LuaValue.of(2400)),
                                "density" to LuaValue.of(420),
                                "min_refresh_hz" to LuaValue.of(60.0),
                                "max_refresh_hz" to LuaValue.of(120.0),
                                "refresh_rates" to LuaValue.array(LuaValue.of(60), LuaValue.of(120)),
                            )
                        } else {
                            applied.add("$method:${args.intOrNull("density", 1..10_000)}")
                            if (method == "set_density") appliedLatch.countDown()
                            LuaValue.Bool(true)
                        }
                    }
                ),
            )
        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("display"), prelude, loadEntry("display"), moduleLoader("display"), registry)
                .use { session ->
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
                    assertTrue("expected 380 in $applied", "set_density:380" in applied)
                }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `firewall extension supports headless hooks and screen UI`() {
        val registry =
            CapabilityRegistry(
                ExtensionTestHarness.coreFunctions(),
                listOf(
                    fakeApi("firewall") { method, _ ->
                        when (method) {
                            "status" ->
                                LuaValue.map(
                                    "supported" to LuaValue.Bool(true),
                                    "mobile_only_supported" to LuaValue.Bool(true),
                                    "gate_on" to LuaValue.Bool(true),
                                    "chain_on" to LuaValue.Bool(true),
                                    "blocked_count" to LuaValue.of(1),
                                )
                            "rules" ->
                                page(
                                    LuaValue.map(
                                        "user_id" to LuaValue.of(0),
                                        "package_name" to LuaValue.of("com.blocked"),
                                        "blocked" to LuaValue.Bool(true),
                                        "mobile_only" to LuaValue.Bool(false),
                                    )
                                )
                            else -> LuaValue.Nil
                        }
                    },
                    fakeApi("apps") { _, _ ->
                        page(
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
                    fakeApi("pins") { _, _ -> page() },
                    fakeApi("prefs") { _, _ -> LuaValue.Bool(true) },
                ),
            )
        val runner = ExtensionHeadlessRunner(prelude, registry)
        val manifest = loadManifest("firewall")
        val entry = loadEntry("firewall")

        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "is_supported", moduleLoader = moduleLoader("firewall")),
        )
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "is_active", moduleLoader = moduleLoader("firewall")),
        )
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "switch_is_on", moduleLoader = moduleLoader("firewall")),
        )
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(false)),
            runner.callHook(
                manifest,
                entry,
                "switch_apply",
                LuaValue.Bool(false),
                moduleLoader = moduleLoader("firewall"),
            ),
        )

        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, moduleLoader("firewall"), registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (
                            st is UiScreenState.Ready &&
                                st.screen.topBar?.displayMenu != null &&
                                st.screen.body is UiNode.ListContainer
                        ) {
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
