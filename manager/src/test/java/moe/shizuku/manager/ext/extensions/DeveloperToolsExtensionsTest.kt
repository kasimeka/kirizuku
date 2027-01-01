package moe.shizuku.manager.ext.extensions

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.api.ApiArgs
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.LogLineTone
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.ui.UiNodeParser
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hermetic tests for developer-tool Lua extensions (`activities`, `appops`, `log`, `files`, `install`, `shell`), and
 * `code_log`.
 */
class DeveloperToolsExtensionsTest {

    private val prelude
        get() = ExtensionTestHarness.prelude

    private fun loadManifest(id: String) = ExtensionTestHarness.loadManifest(id)

    private fun loadEntry(id: String) = ExtensionTestHarness.loadEntry(id)

    private fun moduleLoader(id: String) = ExtensionTestHarness.moduleLoader(id)

    private fun fakeApi(name: String, handler: (String, ApiArgs) -> LuaValue) =
        ExtensionTestHarness.fakeApi(name, handler)

    private fun page(vararg items: LuaValue) = ExtensionTestHarness.page(*items)

    private fun coreFunctions() = ExtensionTestHarness.coreFunctions()

    private fun stubRegistry(): CapabilityRegistry =
        CapabilityRegistry(
            coreFunctions(),
            listOf(
                fakeApi("apps") { _, _ -> page() },
                fakeApi("pins") { _, _ -> page() },
                fakeApi("prefs") { _, _ -> LuaValue.Nil },
                fakeApi("activities") { method, _ -> if (method == "flags") LuaValue.array() else page() },
                fakeApi("app_log") { _, _ -> page() },
                fakeApi("logcat") { method, _ ->
                    when (method) {
                        "capture" ->
                            LuaValue.map(
                                "running" to LuaValue.Bool(false),
                                "bytes" to LuaValue.of(0),
                                "lines" to LuaValue.array(),
                            )
                        else -> page()
                    }
                },
                fakeApi("files") { method, _ ->
                    when (method) {
                        "status" -> LuaValue.map("access" to LuaValue.of("local"))
                        "storages" -> LuaValue.array()
                        else -> page()
                    }
                },
                fakeApi("installer") { method, _ ->
                    when (method) {
                        "options" ->
                            LuaValue.map(
                                "replace" to LuaValue.Bool(true),
                                "location" to LuaValue.of("auto"),
                                "user" to LuaValue.map("kind" to LuaValue.of("current")),
                            )
                        "users" -> LuaValue.array()
                        else -> LuaValue.Nil
                    }
                },
                fakeApi("shell") { _, _ ->
                    LuaValue.map(
                        "uid" to LuaValue.of(2000),
                        "running" to LuaValue.Bool(false),
                        "shizuku_running" to LuaValue.Bool(true),
                        "cwd" to LuaValue.of("/sdcard"),
                        "next" to LuaValue.of(0),
                        "lines" to LuaValue.array(),
                    )
                },
            ),
        )

    @Test
    fun `wave 4 manifests parse with expected ids and capabilities`() {
        val expected =
            mapOf(
                "activities" to setOf(Capability.ACTIVITIES),
                "log" to setOf(Capability.LOGCAT),
                "files" to
                    setOf(
                        Capability.APP,
                        Capability.FILES_PROFILES,
                        Capability.FILES_READ,
                        Capability.FILES_ROOT,
                        Capability.FILES_WRITE,
                        Capability.PREFS,
                    ),
                "app-manager" to
                    setOf(
                        Capability.APP,
                        Capability.APPS_READ,
                        Capability.APPS_MANAGE,
                        Capability.APPS_MANAGE_KIRIZUKU,
                        Capability.APPOPS,
                        Capability.FIREWALL,
                        Capability.FIREWALL_ROOT,
                        Capability.FORCEDARK,
                        Capability.INSTALLER,
                        Capability.MERGESPLITS,
                        Capability.NETWORK_HOLD,
                        Capability.ROTATION,
                        Capability.SERVER_EVENTS,
                    ),
                "shell" to
                    setOf(
                        Capability.APP,
                        Capability.APPS_READ,
                        Capability.CLIPBOARD_READ,
                        Capability.PREFS,
                        Capability.SHELL,
                    ),
            )
        expected.forEach { (id, caps) ->
            val manifest = loadManifest(id)
            assertEquals(id, manifest.id.value)
            assertEquals(caps, manifest.capabilities)
            assertTrue(manifest.hasUi)
        }
    }

    @Test
    fun `wave 4 extensions mount and render initial screens without error`() {
        val ids = listOf("activities", "log", "files", "app-manager", "shell")
        val registry = stubRegistry()
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ids.forEach { id ->
                val manifest = loadManifest(id)
                val ready = CountDownLatch(1)
                var failure: String? = null
                ExtensionSession(manifest, prelude, loadEntry(id), moduleLoader(id), registry).use { session ->
                    val job = scope.launch {
                        session.state.collect { st ->
                            when (st) {
                                is UiScreenState.Ready -> {
                                    if (st.screen.body !is UiNode.ErrorCard) {
                                        ready.countDown()
                                    }
                                }
                                is UiScreenState.Failed -> {
                                    failure = st.message
                                    ready.countDown()
                                }
                                UiScreenState.Loading -> Unit
                            }
                        }
                    }
                    session.start()
                    assertTrue("$id did not reach Ready", ready.await(3, TimeUnit.SECONDS))
                    assertNull("$id failed: $failure", failure)
                    job.cancel()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `code_log parser respects bounds tones and top bar fields`() {
        val overLimit =
            (0 until 3_050).map { i ->
                LuaValue.map(
                    "id" to LuaValue.of(i.toString()),
                    "prefix" to LuaValue.of("12:00"),
                    "bold_tag" to LuaValue.of("TAG"),
                    "text" to LuaValue.of("line $i"),
                    "tone" to LuaValue.of(if (i == 0) "crash" else "primary"),
                )
            }
        val screen =
            UiNodeParser.parseScreen(
                LuaValue.map(
                    "top_bar" to
                        LuaValue.map(
                            "title" to LuaValue.of("Log"),
                            "back_id" to LuaValue.of("nav_up"),
                            "search_mode" to LuaValue.Bool(true),
                            "search_id" to LuaValue.of("q"),
                            "search_query" to LuaValue.of("err"),
                        ),
                    "body" to
                        LuaValue.map(
                            "type" to LuaValue.of("code_log"),
                            "lines" to LuaValue.Array(overLimit),
                            "highlight_query" to LuaValue.of("err"),
                            "scroll_to_index" to LuaValue.of(10),
                            "auto_follow" to LuaValue.Bool(true),
                            "selectable" to LuaValue.Bool(true),
                            "show_jump_to_bottom" to LuaValue.Bool(true),
                        ),
                )
            )
        val topBar = screen.topBar
        assertNotNull(topBar)
        assertEquals("nav_up", topBar?.backId)
        assertTrue(topBar?.searchMode == true)
        val log = screen.body as UiNode.CodeLog
        assertEquals(3_000, log.lines.size)
        assertEquals(LogLineTone.CRASH, log.lines.first().tone)
        assertEquals(LogLineTone.PRIMARY, log.lines[1].tone)
        assertEquals("err", log.highlightQuery)
        assertEquals(10, log.scrollToIndex)
        assertTrue(log.autoFollow)
        assertTrue(log.selectable)
        assertTrue(log.showJumpToBottom)
    }
}
