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
import moe.shizuku.manager.ext.runtime.UiPickerRequest
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hermetic end-to-end tests running utility Lua extensions (`accessibility`, `monet`, `mergesplits`, `wifipasswords`).
 */
class UtilitiesExtensionsTest {

    private val prelude
        get() = ExtensionTestHarness.prelude

    private fun loadManifest(id: String) = ExtensionTestHarness.loadManifest(id)

    private fun loadEntry(id: String) = ExtensionTestHarness.loadEntry(id)

    private fun moduleLoader(id: String) = ExtensionTestHarness.moduleLoader(id)

    private fun fakeApi(name: String, handler: (String, ApiArgs) -> LuaValue) =
        ExtensionTestHarness.fakeApi(name, handler)

    private fun page(vararg items: LuaValue) = ExtensionTestHarness.page(*items)

    private fun coreFunctions() = ExtensionTestHarness.coreFunctions()

    @Test
    fun `accessibility extension lists services toggles and supports is_active`() {
        val calls = mutableListOf<String>()
        val writeLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("accessibility") { method, args ->
                        when (method) {
                            "status" ->
                                LuaValue.map(
                                    "keep_alive" to LuaValue.Bool(true),
                                    "auto_boot" to LuaValue.Bool(true),
                                    "pinned_count" to LuaValue.of(1),
                                    "shizuku_running" to LuaValue.Bool(true),
                                )
                            "services" ->
                                page(
                                    LuaValue.map(
                                        "id" to LuaValue.of("com.a/.Svc"),
                                        "label" to LuaValue.of("Helper"),
                                        "app_label" to LuaValue.of("App A"),
                                        "package_name" to LuaValue.of("com.a"),
                                        "enabled" to LuaValue.Bool(false),
                                        "pinned" to LuaValue.Bool(false),
                                    )
                                )
                            "set_enabled" -> {
                                calls.add("${args.text("id")}:${args.flag("enabled")}")
                                writeLatch.countDown()
                                LuaValue.Nil
                            }
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val manifest = loadManifest("accessibility")
        val entry = loadEntry("accessibility")
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            ExtensionHeadlessRunner(prelude, registry)
                .callHook(manifest, entry, "is_active", moduleLoader = moduleLoader("accessibility")),
        )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, moduleLoader("accessibility"), registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (
                            st is UiScreenState.Ready &&
                                (st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.AppRow } == true
                        ) {
                            loaded.countDown()
                        }
                    }
                }
                session.start()
                assertTrue(loaded.await(3, TimeUnit.SECONDS))
                session.dispatchChange("svc:com.a/.Svc", LuaValue.Bool(true))
                assertTrue("expected set_enabled call in $calls", writeLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected set_enabled call in $calls", calls.contains("com.a/.Svc:true"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `monet extension renders palette grid and applies preset`() {
        val applied = mutableListOf<String>()
        val appliedLatch = CountDownLatch(1)
        val card =
            LuaValue.map(
                "style" to LuaValue.of("VIBRANT"),
                "label" to LuaValue.of("Vibrant"),
                "roles" to LuaValue.map("primary" to LuaValue.of(0xFF3F51B5.toInt())),
                "palettes" to LuaValue.map("primary" to LuaValue.map("90" to LuaValue.of(0xFFDEE0FF.toInt()))),
            )
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("monet") { method, args ->
                        when (method) {
                            "theme" -> LuaValue.map("dark" to LuaValue.Bool(true), "source" to LuaValue.of("absent"))
                            "styles" -> LuaValue.array(card)
                            "apply_preset" -> {
                                applied.add("${args.text("hex")}:${args.text("style")}")
                                appliedLatch.countDown()
                                LuaValue.map("confirmed" to LuaValue.Bool(true))
                            }
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("monet"), prelude, loadEntry("monet"), moduleLoader("monet"), registry).use {
                session ->
                scope.launch {
                    session.state.collect { st ->
                        if (
                            st is UiScreenState.Ready &&
                                (st.screen.body as? UiNode.ListContainer)?.items?.any {
                                    it is UiNode.Grid && it.children.isNotEmpty()
                                } == true
                        ) {
                            rendered.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("expected palette grid", rendered.await(3, TimeUnit.SECONDS))
                session.dispatchChange("style", LuaValue.of("VIBRANT"))
                session.dispatchClick("apply")
                assertTrue("expected 3F51B5:VIBRANT in $applied", appliedLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected 3F51B5:VIBRANT in $applied", applied.contains("3F51B5:VIBRANT"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `mergesplits extension picks bundle toggles mode and merges via SAF`() {
        var merged = emptyList<String>()
        val mergedLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("apks") { method, args ->
                        when (method) {
                            "open" ->
                                LuaValue.map(
                                    "bundle" to LuaValue.of("token"),
                                    "device_defaults" to LuaValue.array(LuaValue.of("base.apk")),
                                    "file_name" to LuaValue.of("demo.apks"),
                                    "suggested_output" to LuaValue.of("demo-merged.apk"),
                                    "splits" to
                                        LuaValue.array(
                                            LuaValue.map(
                                                "name" to LuaValue.of("base.apk"),
                                                "size" to LuaValue.of(100),
                                                "base" to LuaValue.Bool(true),
                                                "matches_device" to LuaValue.Bool(true),
                                            ),
                                            LuaValue.map(
                                                "name" to LuaValue.of("split_config.x86.apk"),
                                                "size" to LuaValue.of(50),
                                                "base" to LuaValue.Bool(false),
                                                "matches_device" to LuaValue.Bool(false),
                                            ),
                                        ),
                                )
                            "merge" -> {
                                merged = args.texts("entries", 8)
                                mergedLatch.countDown()
                                LuaValue.map("job" to LuaValue.of(1))
                            }
                            "job" -> LuaValue.map("state" to LuaValue.of("done"), "size" to LuaValue.of(150))
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val ready = CountDownLatch(1)
        val bundleLoaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("mergesplits"),
                    prelude,
                    loadEntry("mergesplits"),
                    moduleLoader("mergesplits"),
                    registry,
                    pickerHandler = { req ->
                        when (req) {
                            is UiPickerRequest.OpenDocument -> listOf("content://demo.apks")
                            is UiPickerRequest.CreateDocument -> listOf("content://demo-merged.apk")
                            is UiPickerRequest.OpenMultipleDocuments -> emptyList()
                        }
                    },
                )
                .use { session ->
                    scope.launch {
                        session.state.collect { st ->
                            if (st is UiScreenState.Ready) {
                                ready.countDown()
                                if (
                                    (st.screen.body as? UiNode.ListContainer)?.items?.any {
                                        it is UiNode.SegmentedChoice
                                    } == true
                                ) {
                                    bundleLoaded.countDown()
                                }
                            }
                        }
                    }
                    session.start()
                    assertTrue("expected initial screen ready", ready.await(3, TimeUnit.SECONDS))
                    session.dispatchClick("pick_bundle")
                    assertTrue("expected split options after picking bundle", bundleLoaded.await(3, TimeUnit.SECONDS))
                    session.dispatchChange("mode", LuaValue.of("universal"))
                    session.dispatchClick("merge_save")
                    assertTrue("expected merge to execute", mergedLatch.await(3, TimeUnit.SECONDS))
                    assertEquals(listOf("base.apk", "split_config.x86.apk"), merged)
                }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `wifipasswords extension reveals password and opens forget confirm dialog`() {
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("wifi") { method, _ ->
                        when (method) {
                            "status" ->
                                LuaValue.map("enabled" to LuaValue.Bool(true), "connected" to LuaValue.of("HomeNet"))
                            "networks" ->
                                page(
                                    LuaValue.map(
                                        "ssid" to LuaValue.of("HomeNet"),
                                        "password" to LuaValue.of("secret123"),
                                        "security" to LuaValue.of("wpa2"),
                                    )
                                )
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val loaded = CountDownLatch(1)
        val dialogOpen = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("wifipasswords"),
                    prelude,
                    loadEntry("wifipasswords"),
                    moduleLoader("wifipasswords"),
                    registry,
                )
                .use { session ->
                    scope.launch {
                        session.state.collect { st ->
                            if (st is UiScreenState.Ready) {
                                if (
                                    (st.screen.body as? UiNode.ListContainer)?.items?.any {
                                        it is UiNode.SegmentedCard
                                    } == true
                                ) {
                                    loaded.countDown()
                                }
                                if (st.screen.dialog is UiDialog.Confirm) {
                                    dialogOpen.countDown()
                                }
                            }
                        }
                    }
                    session.start()
                    assertTrue(loaded.await(3, TimeUnit.SECONDS))
                    session.dispatchClick("reveal:HomeNet")
                    session.dispatchClick("forget:HomeNet")
                    assertTrue("expected forget confirm dialog", dialogOpen.await(3, TimeUnit.SECONDS))
                }
        } finally {
            scope.cancel()
        }
    }
}
