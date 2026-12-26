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
import moe.shizuku.manager.ext.ui.CardTone
import moe.shizuku.manager.ext.ui.UiDialog
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.ui.UiTone
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hermetic end-to-end tests running device-policy Lua extensions (`autostart`, `ringerlock`, `forcedark`, `rotation`,
 * `deviceinfo`, `powerthermal`).
 */
class DevicePolicyExtensionsTest {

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
    fun `autostart extension loads apps toggles op and supports headless hooks`() {
        val writes = mutableListOf<String>()
        val writeLatch = CountDownLatch(1)
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("autostart") { _, _ ->
                        LuaValue.map("gate_on" to LuaValue.Bool(true), "blocked_count" to LuaValue.of(1))
                    },
                    fakeApi("appops") { method, args ->
                        when (method) {
                            "denied" ->
                                page(LuaValue.map("user_id" to LuaValue.of(0), "package_name" to LuaValue.of("com.a")))
                            "set_blocked" -> {
                                writes.add("${args.text("package_name")}:${args.flag("blocked")}")
                                writeLatch.countDown()
                                LuaValue.Nil
                            }
                            else -> LuaValue.Nil
                        }
                    },
                    fakeApi("apps") { _, _ ->
                        page(
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.a"),
                                "user_id" to LuaValue.of(0),
                                "label" to LuaValue.of("Alpha"),
                                "system" to LuaValue.Bool(false),
                            )
                        )
                    },
                    fakeApi("pins") { _, _ -> page() },
                ),
            )
        val manifest = loadManifest("autostart")
        val entry = loadEntry("autostart")
        val runner = ExtensionHeadlessRunner(prelude, registry)
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "is_active", moduleLoader = moduleLoader("autostart")),
        )
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "switch_is_on", moduleLoader = moduleLoader("autostart")),
        )

        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, moduleLoader("autostart"), registry).use { session ->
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
    fun `ringerlock extension shows its state and exposes headless hooks`() {
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("ringer") { method, args ->
                        when (method) {
                            "status" ->
                                LuaValue.map(
                                    "supported" to LuaValue.Bool(true),
                                    "enabled" to LuaValue.Bool(false),
                                    "locked" to LuaValue.Bool(false),
                                    "has_work" to LuaValue.Bool(false),
                                    "shizuku_running" to LuaValue.Bool(true),
                                )
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val manifest = loadManifest("ringerlock")
        val entry = loadEntry("ringerlock")
        val runner = ExtensionHeadlessRunner(prelude, registry)
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(true)),
            runner.callHook(manifest, entry, "is_supported", moduleLoader = moduleLoader("ringerlock")),
        )
        assertEquals(
            LuaResult.Ok(LuaValue.Bool(false)),
            runner.callHook(manifest, entry, "is_active", moduleLoader = moduleLoader("ringerlock")),
        )

        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest, prelude, entry, moduleLoader("ringerlock"), registry).use { session ->
                scope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            val list = st.screen.body as? UiNode.ListContainer
                            if (list != null && list.items.any { it is UiNode.SegmentedCard }) {
                                ready.countDown()
                            }
                        }
                    }
                }
                session.start()
                assertTrue("expected ringerlock status card", ready.await(3, TimeUnit.SECONDS))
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
                coreFunctions(),
                listOf(
                    fakeApi("force_dark") { method, args ->
                        when (method) {
                            "status" ->
                                LuaValue.map(
                                    "enabled" to LuaValue.Bool(true),
                                    "shizuku_running" to LuaValue.Bool(true),
                                    "apps" to LuaValue.array(LuaValue.of("com.b")),
                                )
                            "set_forced" -> {
                                calls.add("set:${args.text("package_name")}:${args.flag("forced")}")
                                setForcedLatch.countDown()
                                LuaValue.Nil
                            }
                            else -> LuaValue.Nil
                        }
                    },
                    fakeApi("apps") { _, _ ->
                        page(
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.a"),
                                "label" to LuaValue.of("Alpha"),
                                "also_in" to LuaValue.array(LuaValue.of(10)),
                            ),
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.b"),
                                "label" to LuaValue.of("Beta"),
                                "also_in" to LuaValue.array(),
                            ),
                        )
                    },
                ),
            )
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("forcedark"),
                    prelude,
                    loadEntry("forcedark"),
                    moduleLoader("forcedark"),
                    registry,
                )
                .use { session ->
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
                coreFunctions(),
                listOf(
                    fakeApi("rotation") { method, args ->
                        when (method) {
                            "status" ->
                                LuaValue.map(
                                    "supported" to LuaValue.Bool(true),
                                    "enabled" to LuaValue.Bool(true),
                                    "shizuku_running" to LuaValue.Bool(true),
                                    "modes" to LuaValue.map("com.r" to LuaValue.of("portrait")),
                                )
                            "set_mode" -> {
                                writes.add("${args.text("package_name")}:${args.text("mode")}")
                                writeLatch.countDown()
                                LuaValue.Nil
                            }
                            else -> LuaValue.Nil
                        }
                    },
                    fakeApi("apps") { _, _ ->
                        page(
                            LuaValue.map(
                                "package_name" to LuaValue.of("com.r"),
                                "label" to LuaValue.of("Reader"),
                                "also_in" to LuaValue.array(),
                            )
                        )
                    },
                ),
            )
        val dialogShown = CountDownLatch(1)
        val loaded = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("rotation"),
                    prelude,
                    loadEntry("rotation"),
                    moduleLoader("rotation"),
                    registry,
                )
                .use { session ->
                    scope.launch {
                        session.state.collect { st ->
                            if (st is UiScreenState.Ready) {
                                if (
                                    (st.screen.body as? UiNode.ListContainer)?.items?.any { it is UiNode.AppRow } ==
                                        true
                                ) {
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
                coreFunctions(),
                listOf(
                    fakeApi("device") { _, _ ->
                        LuaValue.map(
                            "battery" to
                                LuaValue.map(
                                    "level" to LuaValue.of(82),
                                    "charging" to LuaValue.Bool(true),
                                    "status" to LuaValue.of("charging"),
                                    "plug" to LuaValue.of("usb"),
                                    "temperature_c" to LuaValue.of(31.0),
                                ),
                            "drain" to LuaValue.array(),
                            "history" to
                                LuaValue.array(
                                    LuaValue.map("level" to LuaValue.of(80), "temperature_c" to LuaValue.of(30.0)),
                                    LuaValue.map("level" to LuaValue.of(82), "temperature_c" to LuaValue.of(31.0)),
                                ),
                            "system" to
                                LuaValue.map(
                                    "model" to LuaValue.of("Pixel"),
                                    "android" to LuaValue.of("16"),
                                    "sdk" to LuaValue.of(36),
                                    "kernel" to LuaValue.of("6.1"),
                                    "abi" to LuaValue.of("arm64-v8a"),
                                    "cpu_cores" to LuaValue.of(8),
                                    "uptime_ms" to LuaValue.of(3_720_000),
                                ),
                            "thermal" to LuaValue.array(),
                            "thermal_total" to LuaValue.of(0),
                            "cpu" to LuaValue.map("load" to LuaValue.array(), "processes" to LuaValue.array()),
                            "shizuku" to
                                LuaValue.map(
                                    "running" to LuaValue.Bool(true),
                                    "uid" to LuaValue.of(2000),
                                    "start_method" to LuaValue.of("Wireless"),
                                    "transport" to LuaValue.of("TCP"),
                                    "watchdog" to LuaValue.Bool(false),
                                    "hiding_held" to LuaValue.array(),
                                ),
                        )
                    }
                ),
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("deviceinfo"),
                    prelude,
                    loadEntry("deviceinfo"),
                    moduleLoader("deviceinfo"),
                    registry,
                )
                .use { session ->
                    scope.launch {
                        session.state.collect { st ->
                            val body = (st as? UiScreenState.Ready)?.screen?.body as? UiNode.ListContainer
                            if (body != null) {
                                val items = body.items
                                if (items.any { it is UiNode.Sparkline }) {
                                    assertTrue(items.any { it is UiNode.SegmentedCard })
                                    assertTrue(
                                        items.filterIsInstance<UiNode.Sparkline>().any { it.tone == UiTone.TERTIARY }
                                    )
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
                "can_set_profile" to LuaValue.Bool(false),
                "mode" to LuaValue.of("balanced"),
                "board_temperature_c" to LuaValue.of(41.2),
                "battery_temperature_c" to LuaValue.of(36.0),
                "battery_level" to LuaValue.of(75),
                "charging" to LuaValue.Bool(false),
                "thermal_status" to LuaValue.of(0),
                "profile" to LuaValue.of(10),
                "throttle" to
                    LuaValue.map("kind" to LuaValue.of("mi_thermald"), "worst_cap_percent" to LuaValue.of(72)),
                "clusters" to
                    LuaValue.array(
                        LuaValue.map(
                            "label" to LuaValue.map("kind" to LuaValue.of("big")),
                            "first_core" to LuaValue.of(4),
                            "last_core" to LuaValue.of(7),
                            "governor" to LuaValue.of("walt"),
                            "max_khz" to LuaValue.of(2_000_000),
                            "hardware_max_khz" to LuaValue.of(2_800_000),
                            "now_khz" to LuaValue.of(1_500_000),
                            "cap_percent" to LuaValue.of(72),
                            "capped" to LuaValue.Bool(true),
                        )
                    ),
            )
        val registry =
            CapabilityRegistry(
                coreFunctions(),
                listOf(
                    fakeApi("thermal") { method, args ->
                        when (method) {
                            "telemetry" -> telemetry
                            "set_mode" -> {
                                applied.add(args.text("mode"))
                                appliedLatch.countDown()
                                LuaValue.map("confirmed" to LuaValue.Bool(true), "telemetry" to telemetry)
                            }
                            else -> LuaValue.Nil
                        }
                    }
                ),
            )
        val rendered = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(
                    loadManifest("powerthermal"),
                    prelude,
                    loadEntry("powerthermal"),
                    moduleLoader("powerthermal"),
                    registry,
                )
                .use { session ->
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
