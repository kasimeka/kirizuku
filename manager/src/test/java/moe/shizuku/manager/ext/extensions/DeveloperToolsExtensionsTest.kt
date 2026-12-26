package moe.shizuku.manager.ext.extensions

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.cap.ActivitiesCapability
import moe.shizuku.manager.ext.cap.AppOpsCapability
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionStrings
import moe.shizuku.manager.ext.cap.FilesCapability
import moe.shizuku.manager.ext.cap.InstallerCapability
import moe.shizuku.manager.ext.cap.LogcatCapability
import moe.shizuku.manager.ext.cap.ShellCapability
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.LogLineTone
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.ui.UiNodeParser
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic tests for developer-tool Lua extensions (`activities`, `appops`, `log`, `files`, `install`, `shell`), `code_log`, plurals, and runtime gating. */
class DeveloperToolsExtensionsTest {

    private val prelude get() = ExtensionTestHarness.prelude

    private fun loadManifest(id: String) = ExtensionTestHarness.loadManifest(id)

    private fun loadEntry(id: String) = ExtensionTestHarness.loadEntry(id)

    private fun moduleLoader(id: String) = ExtensionTestHarness.moduleLoader(id)

    private fun fakeProvider(cap: Capability?, slice: String, handler: (String, LuaValue) -> LuaValue) =
        ExtensionTestHarness.fakeProvider(cap, slice, handler)

    private fun coreProvider() = ExtensionTestHarness.coreProvider()

    private fun stubRegistry(): CapabilityRegistry =
        CapabilityRegistry(
            listOf(
                coreProvider(),
                fakeProvider(Capability.APPS_READ, "apps.read") { _, _ -> LuaValue.Array(emptyList()) },
                fakeProvider(Capability.PINS, "pins") { _, _ -> LuaValue.Array(emptyList()) },
                fakeProvider(Capability.PREFS, "prefs") { _, _ -> LuaValue.Nil },
                fakeProvider(Capability.ACTIVITIES, "activities") { _, _ -> LuaValue.Array(emptyList()) },
                fakeProvider(Capability.APPOPS, "appops") { _, _ -> LuaValue.Array(emptyList()) },
                fakeProvider(Capability.LOGCAT, "logcat") { method, _ ->
                    if (method == "capture_state") {
                        LuaValue.map(
                            "running" to LuaValue.Bool(false),
                            "scope_label" to LuaValue.of(""),
                            "bytes" to LuaValue.of(0),
                            "lines" to LuaValue.Array(emptyList()),
                        )
                    } else {
                        LuaValue.Array(emptyList())
                    }
                },
                fakeProvider(Capability.FILES, "files") { method, _ ->
                    when (method) {
                        "is_available" -> LuaValue.map("available" to LuaValue.Bool(true))
                        "list" -> LuaValue.map("ok" to LuaValue.Bool(true), "entries" to LuaValue.Array(emptyList()))
                        else -> LuaValue.map("ok" to LuaValue.Bool(true))
                    }
                },
                fakeProvider(Capability.FILES_READ, "files_read") { method, _ ->
                    when (method) {
                        "is_available" -> LuaValue.map("available" to LuaValue.Bool(true))
                        "storages" -> LuaValue.map("storages" to LuaValue.Array(emptyList()))
                        "list" -> LuaValue.map("ok" to LuaValue.Bool(true), "truncated" to LuaValue.Bool(false), "entries" to LuaValue.Array(emptyList()))
                        else -> LuaValue.map("ok" to LuaValue.Bool(true))
                    }
                },
                fakeProvider(Capability.FILES_WRITE, "files_write") { _, _ ->
                    LuaValue.map("ok" to LuaValue.Bool(true))
                },
                fakeProvider(Capability.INSTALLER, "installer") { method, _ ->
                    when (method) {
                        "load_options" -> LuaValue.map("replace" to LuaValue.Bool(true), "sdk" to LuaValue.of(35))
                        "consume_pending_launch" -> LuaValue.Nil
                        else -> LuaValue.Array(emptyList())
                    }
                },
                fakeProvider(Capability.SHELL, "shell") { method, _ ->
                    if (method == "init_session") {
                        LuaValue.map(
                            "uid" to LuaValue.of(2000),
                            "running" to LuaValue.Bool(false),
                            "shizuku_running" to LuaValue.Bool(true),
                            "cwd" to LuaValue.of("/sdcard"),
                            "cursor" to LuaValue.of(0),
                            "lines" to LuaValue.Array(emptyList()),
                        )
                    } else {
                        LuaValue.Array(emptyList())
                    }
                },
            )
        )

    @Test
    fun `wave 4 manifests parse with expected ids and capabilities`() {
        val expected =
            mapOf(
                "activities" to setOf(Capability.ACTIVITIES),
                "appops" to setOf(Capability.APPS_READ, Capability.APPOPS, Capability.PINS),
                "log" to setOf(Capability.LOGCAT),
                "files" to setOf(Capability.FILES_READ, Capability.FILES_WRITE, Capability.PREFS),
                "install" to setOf(Capability.INSTALLER),
                "shell" to setOf(Capability.SHELL, Capability.APPS_READ, Capability.PREFS),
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
        val ids = listOf("activities", "appops", "log", "files", "install", "shell")
        val registry = stubRegistry()
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            ids.forEach { id ->
                val manifest = loadManifest(id)
                val ready = CountDownLatch(1)
                var failure: String? = null
                ExtensionSession(manifest, prelude, loadEntry(id), moduleLoader(id), registry).use { session ->
                    val job =
                        scope.launch {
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

    @Test
    fun `extension strings registers plural resources`() {
        ExtensionStrings.registerPlurals(mapOf("test_plural_key" to 12345))
        assertEquals(12345, ExtensionStrings.pluralResId("test_plural_key"))
        assertNull(ExtensionStrings.pluralResId("missing_plural_key"))
    }

    @Test
    fun `runtime permission gating separates sensitive writes from reads`() {
        val ctx = android.content.ContextWrapper(null)
        val activities = ActivitiesCapability(ctx)
        val appops = AppOpsCapability()
        val logcat = LogcatCapability(ctx)
        val files = FilesCapability(ctx)
        val installer = InstallerCapability(ctx)
        val shell = ShellCapability(ctx)

        assertTrue(activities.requiresRuntimeGrant("launch_activity"))
        assertFalse(activities.requiresRuntimeGrant("list_apps"))

        assertTrue(appops.requiresRuntimeGrant("set_op"))
        assertFalse(appops.requiresRuntimeGrant("read_op_modes"))

        assertTrue(logcat.requiresRuntimeGrant("capture_start"))
        assertFalse(logcat.requiresRuntimeGrant("app_entries"))

        assertTrue(files.requiresRuntimeGrant("list"))
        assertFalse(files.requiresRuntimeGrant("is_available"))

        assertTrue(installer.requiresRuntimeGrant("start_install"))
        assertFalse(installer.requiresRuntimeGrant("load_options"))

        assertTrue(shell.requiresRuntimeGrant("submit"))
        assertFalse(shell.requiresRuntimeGrant("suggestions"))
    }
}
