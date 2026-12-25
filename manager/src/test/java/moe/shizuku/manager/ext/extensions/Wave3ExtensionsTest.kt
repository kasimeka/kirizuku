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
import moe.shizuku.manager.ext.runtime.UiPickerRequest
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic end-to-end tests running the 4 built-in Wave 3 Lua extensions on real Lua 5.4.9. */
class Wave3ExtensionsTest {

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

    private fun coreProvider(): CapabilityProvider =
        fakeProvider(null, "core") { method, args ->
            when (method) {
                "shizuku_status" -> LuaValue.map("running" to LuaValue.Bool(true), "uid" to LuaValue.of(2000))
                "i18n" -> LuaValue.Str(args.asMapOrNull()?.get("key").asStrOrNull().orEmpty())
                "clipboard_copy" -> LuaValue.Bool(true)
                else -> LuaValue.Nil
            }
        }

    @Test
    fun `accessibility extension lists services toggles and supports is_active`() {
        val calls = mutableListOf<String>()
        val writeLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.ACCESSIBILITY, "accessibility") { method, args ->
                        when (method) {
                            "is_active" -> LuaValue.Bool(true)
                            "list_services" ->
                                LuaValue.map(
                                    "keep_alive" to LuaValue.Bool(true),
                                    "auto_boot" to LuaValue.Bool(true),
                                    "running" to LuaValue.Bool(true),
                                    "services" to
                                        LuaValue.array(
                                            LuaValue.map(
                                                "id" to LuaValue.of("com.a/.Svc"),
                                                "label" to LuaValue.of("Helper"),
                                                "app_label" to LuaValue.of("App A"),
                                                "package_name" to LuaValue.of("com.a"),
                                                "enabled" to LuaValue.Bool(false),
                                                "pinned" to LuaValue.Bool(false),
                                            )
                                        ),
                                )
                            "set_enabled" -> {
                                val m = args.asMapOrNull().orEmpty()
                                calls.add("${m["id"].asStrOrNull()}:${m["enabled"].asBoolOrNull()}")
                                writeLatch.countDown()
                                LuaValue.Bool(true)
                            }
                            else -> LuaValue.Bool(true)
                        }
                    },
                )
            )
        val manifest = loadManifest("accessibility")
        val entry = loadEntry("accessibility")
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            ExtensionHeadlessRunner(prelude, registry).callHook(manifest, entry, "is_active"),
        )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready && (st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.AppRow } == true) {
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
                "value" to LuaValue.of("VIBRANT"),
                "label" to LuaValue.of("Vibrant"),
                "selected" to LuaValue.Bool(false),
                "surface_argb" to LuaValue.of(0xFF121212.toInt()),
                "on_surface_argb" to LuaValue.of(0xFFFFFFFF.toInt()),
                "primary_argb" to LuaValue.of(0xFF3F51B5.toInt()),
                "on_primary_argb" to LuaValue.of(0xFFFFFFFF.toInt()),
                "primary_container_argb" to LuaValue.of(0xFF303F9F.toInt()),
                "on_primary_container_argb" to LuaValue.of(0xFFFFFFFF.toInt()),
                "strip_argbs" to LuaValue.array(LuaValue.of(0xFF3F51B5.toInt())),
            )
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.MONET, "monet") { method, args ->
                        when (method) {
                            "read_state" ->
                                LuaValue.map(
                                    "running" to LuaValue.Bool(true),
                                    "dark" to LuaValue.Bool(true),
                                    "applied_text" to LuaValue.of("Absent"),
                                    "seed_hex" to LuaValue.of("3F51B5"),
                                    "seed_argb" to LuaValue.of(0xFF3F51B5.toInt()),
                                    "hue" to LuaValue.of(231.0),
                                    "saturation" to LuaValue.of(0.48),
                                    "value" to LuaValue.of(0.71),
                                    "style" to LuaValue.of("TONAL_SPOT"),
                                )
                            "preview_styles" -> LuaValue.array(card)
                            "apply_preset" -> {
                                val m = args.asMapOrNull().orEmpty()
                                applied.add("${m["hex"].asStrOrNull()}:${m["style"].asStrOrNull()}")
                                appliedLatch.countDown()
                                LuaValue.map("outcome" to LuaValue.of("applied"), "applied_text" to LuaValue.of("OK"))
                            }
                            else -> LuaValue.Nil
                        }
                    },
                )
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("monet"), prelude, loadEntry("monet"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready && (st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.PaletteGrid && it.items.isNotEmpty() } == true) {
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
        var merged = false
        val mergedLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.MERGESPLITS, "mergesplits") { method, _ ->
                        when (method) {
                            "inspect_bundle" ->
                                LuaValue.map(
                                    "ok" to LuaValue.Bool(true),
                                    "file_name" to LuaValue.of("demo.apks"),
                                    "suggested_output" to LuaValue.of("demo-merged.apk"),
                                    "splits" to
                                        LuaValue.array(
                                            LuaValue.map("name" to LuaValue.of("base.apk"), "size_bytes" to LuaValue.of(100), "is_base" to LuaValue.Bool(true), "matches_device" to LuaValue.Bool(true)),
                                            LuaValue.map("name" to LuaValue.of("split_config.x86.apk"), "size_bytes" to LuaValue.of(50), "is_base" to LuaValue.Bool(false), "matches_device" to LuaValue.Bool(false)),
                                        ),
                                )
                            "merge" -> {
                                merged = true
                                mergedLatch.countDown()
                                LuaValue.map("ok" to LuaValue.Bool(true), "size_bytes" to LuaValue.of(150))
                            }
                            else -> LuaValue.Nil
                        }
                    },
                )
            )
        val ready = CountDownLatch(1)
        val bundleLoaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                loadManifest("mergesplits"),
                prelude,
                loadEntry("mergesplits"),
                { null },
                registry,
                pickerHandler = { req ->
                    when (req) {
                        is UiPickerRequest.OpenDocument -> listOf("content://demo.apks")
                        is UiPickerRequest.CreateDocument -> listOf("content://demo-merged.apk")
                        is UiPickerRequest.OpenMultipleDocuments -> emptyList()
                    }
                },
            ).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            ready.countDown()
                            if ((st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.SegmentedChoice } == true) {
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
                assertTrue("expected merge to execute", merged)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `wifipasswords extension reveals password and opens forget confirm dialog`() {
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.WIFI, "wifi") { method, _ ->
                        when (method) {
                            "list_networks" ->
                                LuaValue.map(
                                    "status" to LuaValue.of("ok"),
                                    "wifi_enabled" to LuaValue.Bool(true),
                                    "connected" to LuaValue.of("HomeNet"),
                                    "networks" to
                                        LuaValue.array(
                                            LuaValue.map(
                                                "ssid" to LuaValue.of("HomeNet"),
                                                "password" to LuaValue.of("secret123"),
                                                "security" to LuaValue.of("WPA2"),
                                            )
                                        ),
                                )
                            else -> LuaValue.Bool(true)
                        }
                    },
                )
            )
        val loaded = CountDownLatch(1)
        val dialogOpen = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("wifipasswords"), prelude, loadEntry("wifipasswords"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            if ((st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.SegmentedCard } == true) {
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
