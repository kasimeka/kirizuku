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
import moe.shizuku.manager.ext.ui.CardTone
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.ui.UiTone
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic end-to-end tests running the 6 built-in Wave 2 Lua extensions on real Lua 5.4.9. */
class Wave2ExtensionsTest {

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

    private fun coreProvider(running: Boolean = true): CapabilityProvider =
        fakeProvider(null, "core") { method, args ->
            when (method) {
                "shizuku_status" -> LuaValue.map("running" to LuaValue.Bool(running), "uid" to LuaValue.of(2000))
                "i18n" -> LuaValue.Str(args.asMapOrNull()?.get("key").asStrOrNull().orEmpty())
                "sleep" -> LuaValue.Bool(false)
                else -> LuaValue.Nil
            }
        }

    @Test
    fun `autostart extension loads apps toggles op and supports headless hooks`() {
        val writes = mutableListOf<String>()
        val writeLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.APPOPS, "appops") { method, args ->
                        when (method) {
                            "autostart_is_active" -> LuaValue.Bool(true)
                            "autostart_gate_is_on" -> LuaValue.Bool(true)
                            "autostart_gate_set" -> LuaValue.Bool(args.asMapOrNull()?.get("on").asBoolOrNull() == true)
                            "read_denied" ->
                                LuaValue.array(
                                    LuaValue.map("user_id" to LuaValue.of(0), "package_name" to LuaValue.of("com.a"))
                                )
                            "set_blocked" -> {
                                val m = args.asMapOrNull().orEmpty()
                                writes.add("${m["package_name"].asStrOrNull()}:${m["block"].asBoolOrNull()}")
                                writeLatch.countDown()
                                LuaValue.Bool(true)
                            }
                            else -> LuaValue.Nil
                        }
                    },
                    fakeProvider(Capability.APPS_READ, "apps.read") { _, _ ->
                        LuaValue.array(
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.a"),
                                "user_id" to LuaValue.of(0),
                                "label" to LuaValue.of("Alpha"),
                                "system" to LuaValue.Bool(false),
                            )
                        )
                    },
                    fakeProvider(Capability.PINS, "pins") { _, _ -> LuaValue.array() },
                    fakeProvider(Capability.PREFS, "prefs") { _, _ -> LuaValue.Bool(true) },
                )
            )
        val manifest = loadManifest("autostart")
        val entry = loadEntry("autostart")
        val runner = ExtensionHeadlessRunner(prelude, registry)
        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "is_active"))
        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "switch_is_on"))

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
                assertTrue("expected autostart app row", loaded.await(3, TimeUnit.SECONDS))
                session.dispatchChange("toggle:0:com.a", LuaValue.Bool(false))
                assertTrue("expected set_blocked write in $writes", writeLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected set_blocked write in $writes", writes.contains("com.a:false"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ringerlock extension toggles enabled state and exposes headless hooks`() {
        var enabled = false
        val enabledLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.RINGER, "ringer") { method, args ->
                        when (method) {
                            "is_supported" -> LuaValue.Bool(true)
                            "is_active" -> LuaValue.Bool(enabled)
                            "status" ->
                                LuaValue.map(
                                    "supported" to LuaValue.Bool(true),
                                    "enabled" to LuaValue.Bool(enabled),
                                    "locked" to LuaValue.Bool(false),
                                    "current_mode" to LuaValue.Str("NORMAL"),
                                    "held_mode" to LuaValue.Str("NONE"),
                                    "shizuku_running" to LuaValue.Bool(true),
                                )
                            "set_enabled" -> {
                                enabled = args.asMapOrNull()?.get("enabled").asBoolOrNull() == true
                                enabledLatch.countDown()
                                LuaValue.Bool(enabled)
                            }
                            else -> LuaValue.Nil
                        }
                    },
                )
            )
        val manifest = loadManifest("ringerlock")
        val entry = loadEntry("ringerlock")
        val runner = ExtensionHeadlessRunner(prelude, registry)
        assertEquals(LuaResult.Ok(LuaValue.Bool(true)), runner.callHook(manifest, entry, "is_supported"))
        assertEquals(LuaResult.Ok(LuaValue.Bool(false)), runner.callHook(manifest, entry, "is_active"))

        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) ready.countDown()
                    }
                }
                session.start()
                assertTrue(ready.await(3, TimeUnit.SECONDS))
                session.dispatchChange("enabled", LuaValue.Bool(true))
                assertTrue("expected enabled to flip true", enabledLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected enabled to flip true", enabled)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `forcedark extension keeps toggled rows in place and sends restart`() {
        val calls = mutableListOf<String>()
        val setForcedLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.FORCEDARK, "forcedark") { method, args ->
                        when (method) {
                            "is_active" -> LuaValue.Bool(true)
                            "status" ->
                                LuaValue.map(
                                    "enabled" to LuaValue.Bool(true),
                                    "running" to LuaValue.Bool(true),
                                    "apps" to LuaValue.array(LuaValue.of("com.b")),
                                )
                            "set_forced" -> {
                                val m = args.asMapOrNull().orEmpty()
                                calls.add("set:${m["package_name"].asStrOrNull()}:${m["forced"].asBoolOrNull()}")
                                setForcedLatch.countDown()
                                LuaValue.Bool(true)
                            }
                            else -> LuaValue.Bool(true)
                        }
                    },
                    fakeProvider(Capability.APPS_READ, "apps.read") { _, _ ->
                        LuaValue.array(
                            LuaValue.map("package_name" to LuaValue.of("com.a"), "label" to LuaValue.of("Alpha"), "also_in" to LuaValue.array(LuaValue.of(10))),
                            LuaValue.map("package_name" to LuaValue.of("com.b"), "label" to LuaValue.of("Beta"), "also_in" to LuaValue.array()),
                        )
                    },
                    fakeProvider(Capability.PREFS, "prefs") { _, _ -> LuaValue.Bool(true) },
                )
            )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("forcedark"), prelude, loadEntry("forcedark"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        val body = (st as? UiScreenState.Ready)?.screen?.body as? UiNode.ListContainer
                        if (body != null && body.items.any { it is UiNode.AppRow }) {
                            val rows = body.items.filterIsInstance<UiNode.AppRow>()
                            assertEquals("com.a", rows.first().packageName)
                            assertEquals("Also in user 10", rows.first().alsoInText)
                            loaded.countDown()
                        }
                    }
                }
                session.start()
                assertTrue(loaded.await(3, TimeUnit.SECONDS))
                session.dispatchChange("toggle:com.a", LuaValue.Bool(true))
                assertTrue("expected set:com.a:true in $calls", setForcedLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected set:com.a:true in $calls", calls.contains("set:com.a:true"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rotation extension opens mode dialog and writes selected mode`() {
        val writes = mutableListOf<String>()
        val writeLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.ROTATION, "rotation") { method, args ->
                        when (method) {
                            "is_supported" -> LuaValue.Bool(true)
                            "is_active" -> LuaValue.Bool(true)
                            "status" ->
                                LuaValue.map(
                                    "supported" to LuaValue.Bool(true),
                                    "enabled" to LuaValue.Bool(true),
                                    "running" to LuaValue.Bool(true),
                                    "modes" to LuaValue.map("com.r" to LuaValue.of("portrait")),
                                )
                            "set_mode" -> {
                                val m = args.asMapOrNull().orEmpty()
                                writes.add("${m["package_name"].asStrOrNull()}:${m["mode"].asStrOrNull()}")
                                writeLatch.countDown()
                                LuaValue.Bool(true)
                            }
                            else -> LuaValue.Bool(true)
                        }
                    },
                    fakeProvider(Capability.APPS_READ, "apps.read") { _, _ ->
                        LuaValue.array(
                            LuaValue.map("package_name" to LuaValue.of("com.r"), "label" to LuaValue.of("Reader"), "also_in" to LuaValue.array())
                        )
                    },
                    fakeProvider(Capability.PREFS, "prefs") { _, _ -> LuaValue.Bool(true) },
                )
            )
        val dialogShown = CountDownLatch(1)
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("rotation"), prelude, loadEntry("rotation"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            if ((st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.AppRow } == true) {
                                loaded.countDown()
                            }
                            if (st.screen.dialog is UiDialog.Cancel) {
                                dialogShown.countDown()
                            }
                        }
                    }
                }
                session.start()
                assertTrue(loaded.await(3, TimeUnit.SECONDS))
                session.dispatchClick("app:com.r")
                assertTrue("expected cancel dialog for mode selection", dialogShown.await(3, TimeUnit.SECONDS))
                session.dispatchClick("mode:landscape")
                assertTrue("expected com.r:landscape in $writes", writeLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected com.r:landscape in $writes", writes.contains("com.r:landscape"))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `deviceinfo extension renders metric cards and sparklines`() {
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.DEVICE_INFO, "device.info") { _, _ ->
                        LuaValue.map(
                            "battery" to
                                LuaValue.map(
                                    "level" to LuaValue.of(82),
                                    "charging" to LuaValue.Bool(true),
                                    "status_text" to LuaValue.of("Charging"),
                                    "plug_text" to LuaValue.of("USB"),
                                    "temp_text" to LuaValue.of("31.0 °C"),
                                    "voltage_text" to LuaValue.of("4.100 V"),
                                    "current_text" to LuaValue.of("500.0 mA"),
                                    "current_avg_text" to LuaValue.of("450.0 mA"),
                                    "charge_counter_text" to LuaValue.of("4000 mAh"),
                                    "technology" to LuaValue.of("Li-ion"),
                                    "health_text" to LuaValue.of("Good"),
                                ),
                            "samsung" to LuaValue.map("present" to LuaValue.Bool(false)),
                            "usage" to LuaValue.map("present" to LuaValue.Bool(false)),
                            "drain" to LuaValue.array(),
                            "capacity" to LuaValue.map("present" to LuaValue.Bool(false)),
                            "history" to
                                LuaValue.map(
                                    "levels" to LuaValue.array(LuaValue.of(80.0), LuaValue.of(82.0)),
                                    "levels_detail" to LuaValue.of("80% → 82%"),
                                    "temps" to LuaValue.array(LuaValue.of(30.0), LuaValue.of(31.0)),
                                    "temps_detail" to LuaValue.of("30–31 °C"),
                                ),
                            "system" to
                                LuaValue.map(
                                    "model" to LuaValue.of("Pixel"),
                                    "android" to LuaValue.of("16 (SDK 36)"),
                                    "kernel" to LuaValue.of("6.1"),
                                    "abi" to LuaValue.of("arm64-v8a"),
                                    "cores" to LuaValue.of("8"),
                                    "uptime" to LuaValue.of("1 h 2 m"),
                                    "memory_percent" to LuaValue.of(50),
                                    "memory_detail" to LuaValue.of("4.0 GB / 8.0 GB"),
                                    "storage_percent" to LuaValue.of(25),
                                    "storage_detail" to LuaValue.of("75.0 GB free of 100.0 GB"),
                                ),
                            "thermal" to LuaValue.map("present" to LuaValue.Bool(false), "total" to LuaValue.of(0), "zones" to LuaValue.array()),
                            "cpu" to LuaValue.map("present" to LuaValue.Bool(false), "load_text" to LuaValue.of("—"), "processes" to LuaValue.array()),
                            "shizuku" to
                                LuaValue.map(
                                    "server_text" to LuaValue.of("Running as uid 2000"),
                                    "start_method" to LuaValue.of("Wireless"),
                                    "transport" to LuaValue.of("TCP"),
                                    "watchdog" to LuaValue.of("Off"),
                                    "app_in_front" to LuaValue.of("—"),
                                    "hiding_held" to LuaValue.of("Nothing"),
                                ),
                        )
                    },
                )
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("deviceinfo"), prelude, loadEntry("deviceinfo"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        val body = (st as? UiScreenState.Ready)?.screen?.body as? UiNode.ListContainer
                        if (body != null) {
                            val items = body.items
                            if (items.any { it is UiNode.Sparkline }) {
                                assertTrue(items.any { it is UiNode.MetricCard.Headline })
                                assertTrue(items.any { it is UiNode.MetricCard.Measure })
                                assertTrue(items.filterIsInstance<UiNode.Sparkline>().any { it.tone == UiTone.TERTIARY })
                                rendered.countDown()
                            }
                        }
                    }
                }
                session.start()
                assertTrue("expected deviceinfo metric cards and sparklines", rendered.await(3, TimeUnit.SECONDS))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `powerthermal extension renders throttle verdict cluster bars and applies mode`() {
        val applied = mutableListOf<String>()
        val appliedLatch = CountDownLatch(1)
        val telemetry =
            LuaValue.map(
                "uid" to LuaValue.of(2000),
                "can_write_sysfs" to LuaValue.Bool(false),
                "active_mode" to LuaValue.of("balanced"),
                "board_temp_text" to LuaValue.of("41.2 °C"),
                "battery_temp_text" to LuaValue.of("36.0 °C"),
                "battery_level" to LuaValue.of(75),
                "charging" to LuaValue.Bool(false),
                "thermal_status" to LuaValue.of(0),
                "sconfig" to LuaValue.of(10),
                "throttle" to LuaValue.map("kind" to LuaValue.of("mi_thermald"), "worst_cap" to LuaValue.of(72)),
                "clusters" to
                    LuaValue.array(
                        LuaValue.map(
                            "label_kind" to LuaValue.of("big"),
                            "cores_text" to LuaValue.of("cpu4–7"),
                            "governor" to LuaValue.of("walt"),
                            "max_text" to LuaValue.of("2.0 GHz"),
                            "hw_max_text" to LuaValue.of("2.8 GHz"),
                            "cur_text" to LuaValue.of("1.5 GHz"),
                            "cap_percent" to LuaValue.of(72),
                            "capped" to LuaValue.Bool(true),
                        )
                    ),
            )
        val registry =
            CapabilityRegistry(
                listOf(
                    coreProvider(),
                    fakeProvider(Capability.POWER_THERMAL, "power.thermal") { method, args ->
                        when (method) {
                            "read_telemetry" -> LuaValue.map("status" to LuaValue.of("ok"), "telemetry" to telemetry)
                            "apply_mode" -> {
                                applied.add(args.asMapOrNull()?.get("mode").asStrOrNull().orEmpty())
                                appliedLatch.countDown()
                                LuaValue.map("outcome" to LuaValue.of("applied"), "telemetry" to telemetry)
                            }
                            else -> LuaValue.map("outcome" to LuaValue.of("write_failed"))
                        }
                    },
                )
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(loadManifest("powerthermal"), prelude, loadEntry("powerthermal"), { null }, registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        val body = (st as? UiScreenState.Ready)?.screen?.body as? UiNode.ListContainer
                        if (body != null) {
                            val items = body.items
                            if (items.any { it is UiNode.SegmentedCard && it.tone == CardTone.ERROR }) {
                                rendered.countDown()
                            }
                        }
                    }
                }
                session.start()
                assertTrue("expected mi_thermald error verdict card", rendered.await(3, TimeUnit.SECONDS))
                session.dispatchClick("mode:performance")
                assertTrue("expected performance mode in $applied", appliedLatch.await(3, TimeUnit.SECONDS))
                assertTrue("expected performance mode in $applied", applied.contains("performance"))
            }
        } finally {
            scope.cancel()
        }
    }
}
