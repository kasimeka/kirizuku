package moe.shizuku.manager.ext.extensions

import java.io.File
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.junit.Assert.fail

/**
 * Hermetic Lua extension test runner executed directly inside `kirizuku-extensions-api`'s
 * public `LuaVm` with the real `_prelude.lua` and module loader.
 */
internal object LuaExtensionTestRunner {
    data class TestCaseResult(val name: String, val ok: Boolean, val error: String?)

    data class SuiteResult(val extensionId: String, val passed: Int, val failed: Int, val cases: List<TestCaseResult>)

    private val repoExtRoot: File by lazy {
        val candidates =
            listOf(
                File("../../kirizuku-extensions"),
                File("../kirizuku-extensions"),
                File("/data/data/com.termux/files/home/kirizuku-extensions"),
            )
        candidates.firstOrNull { File(it, "test/kiri_test.lua").isFile }
            ?: error("Could not locate kirizuku-extensions/test/kiri_test.lua")
    }

    fun hasTestFile(extensionId: String): Boolean = File(repoExtRoot, "extensions/$extensionId/test.lua").isFile

    fun listExtensionIds(): List<String> =
        File(repoExtRoot, "extensions")
            .listFiles { f -> f.isDirectory && File(f, "manifest.lua").isFile }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()

    fun runSuite(extensionId: String): SuiteResult {
        val extDir = File(repoExtRoot, "extensions/$extensionId")
        val testFile = File(extDir, "test.lua")
        if (!testFile.isFile) {
            return SuiteResult(extensionId, 0, 1, listOf(TestCaseResult("load", false, "missing ${testFile.path}")))
        }

        val limits = VmLimits(bytesMax = 16L * 1024 * 1024, instructionsMax = 5_000_000L)
        return LuaVm(limits).use { vm ->
            when (val res = vm.loadChunk("_prelude", ExtensionTestHarness.prelude)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err -> error("prelude failed: ${res.error}")
            }

            val setup =
                buildString {
                    appendLine("__kiri_modules = {}")
                    appendLine("__kiri_loaded = {}")
                    appendLine("__kiri_contracts = {")
                    for ((slice, methods) in CAPABILITY_CONTRACTS) {
                        val entries = methods.joinToString(", ") { "[${luaQuote(it)}] = true" }
                        appendLine("  [${luaQuote(slice)}] = { $entries },")
                    }
                    appendLine("}")
                    appendLine("function __kiri_register(name, fn) __kiri_modules[name] = fn end")
                    appendLine("function require(name)")
                    appendLine("  if __kiri_loaded[name] ~= nil then return __kiri_loaded[name] end")
                    appendLine("  local fn = __kiri_modules[name]")
                    appendLine("  if not fn then error('module not found: ' .. tostring(name), 2) end")
                    appendLine("  local v = fn()")
                    appendLine("  if v == nil then v = true end")
                    appendLine("  __kiri_loaded[name] = v")
                    appendLine("  return v")
                    appendLine("end")
                }
            when (val res = vm.loadChunk("_test_setup", setup)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err -> error("test setup failed: ${res.error}")
            }

            val moduleFiles = linkedMapOf<String, File>()
            moduleFiles["kiri_test"] = File(repoExtRoot, "test/kiri_test.lua")
            val libDir = File(repoExtRoot, "lib")
            if (libDir.isDirectory) {
                libDir.walkTopDown().filter { it.isFile && it.extension == "lua" }.forEach { f ->
                    val mod = "lib." + f.relativeTo(libDir).path.removeSuffix(".lua").replace(File.separatorChar, '.')
                    moduleFiles[mod] = f
                }
            }
            extDir.walkTopDown().filter { it.isFile && it.extension == "lua" && it.name != "test.lua" }.forEach { f ->
                val mod = f.relativeTo(extDir).path.removeSuffix(".lua").replace(File.separatorChar, '.')
                moduleFiles[mod] = f
            }

            for ((modName, file) in moduleFiles) {
                val src = "local _M = function()\n${file.readText()}\nend\n__kiri_register(${luaQuote(modName)}, _M)\n"
                when (val res = vm.loadChunk(modName, src)) {
                    is LuaResult.Ok -> Unit
                    is LuaResult.Err ->
                        return@use SuiteResult(
                            extensionId,
                            0,
                            1,
                            listOf(TestCaseResult("load:$modName", false, res.error.message)),
                        )
                }
            }

            val runnerSrc =
                """
                function __kiri_run_suite()
                  local kiri_test = require("kiri_test")
                  local suite = (function()
                ${testFile.readText()}
                  end)()
                  return kiri_test.run(suite)
                end
                """.trimIndent()
            when (val res = vm.loadChunk("$extensionId/test.lua", runnerSrc)) {
                is LuaResult.Ok -> Unit
                is LuaResult.Err ->
                    return@use SuiteResult(
                        extensionId,
                        0,
                        1,
                        listOf(TestCaseResult("compile:test.lua", false, res.error.message)),
                    )
            }

            val exec =
                vm.call("__kiri_run_suite") { slice, method, args ->
                    when (slice) {
                        "core" ->
                            when (method) {
                                "i18n", "i18n_plural" -> LuaValue.Str(args.asMapOrNull()?.get("key").asStrOrNull().orEmpty())
                                "shizuku_status" -> LuaValue.map("running" to LuaValue.Bool(true), "uid" to LuaValue.of(2000))
                                else -> LuaValue.Nil
                            }
                        else -> LuaValue.Nil
                    }
                }
            val result =
                when (exec) {
                    is LuaResult.Ok -> exec.value
                    is LuaResult.Err ->
                        return@use SuiteResult(
                            extensionId,
                            0,
                            1,
                            listOf(TestCaseResult("run:test.lua", false, exec.error.message)),
                        )
                }

            val map = result.asMapOrNull().orEmpty()
            val passed = map["passed"].asIntOrNull() ?: 0
            val failed = map["failed"].asIntOrNull() ?: 0
            val cases =
                map["results"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                    val em = entry.asMapOrNull() ?: return@mapNotNull null
                    TestCaseResult(
                        name = em["name"].asStrOrNull().orEmpty(),
                        ok = em["ok"].asBoolOrNull() == true,
                        error = em["error"].asStrOrNull(),
                    )
                }
            SuiteResult(extensionId, passed, failed, cases)
        }
    }

    private val CAPABILITY_CONTRACTS: Map<String, Set<String>> =
        mapOf(
            "accessibility" to setOf("list_services", "set_enabled", "set_keep_alive", "set_auto_boot", "is_active"),
            "activities" to
                setOf(
                    "list_apps",
                    "list_activities",
                    "saved_list",
                    "saved_toggle",
                    "saved_remove",
                    "list_flags",
                    "parse_uri",
                    "query_targets",
                    "launch_activity",
                    "launch_saved",
                    "launch_intent",
                    "send_broadcast",
                ),
            "appops" to
                setOf("read_denied", "set_blocked", "read_op_modes", "set_op", "autostart_gate_is_on", "autostart_gate_set", "autostart_is_active"),
            "apps.read" to setOf("list_installed", "list_installed_copies", "list_launchable"),
            "core" to setOf("toast", "shizuku_status", "clipboard_copy", "clipboard_read", "read_uri", "write_uri", "json_encode", "json_decode", "sleep"),
            "device.info" to setOf("snapshot"),
            "display" to setOf("read", "set_size", "reset_size", "set_density", "reset_density", "set_min_refresh", "reset_min_refresh", "set_max_refresh", "reset_max_refresh"),
            "files_read" to setOf("is_available", "storages", "list", "stat", "preview", "read_text", "archive_list", "open_with", "accepts_install", "open_installer"),
            "files_write" to setOf("mkdir", "create_file", "rename", "chmod", "chown", "write_text", "archive_extract", "archive_create", "start_op", "op_status", "cancel_op", "start_job", "job_status", "resolve_conflict", "cancel_job"),
            "firewall" to setOf("is_supported", "is_active", "is_chain_on", "set_chain_on", "read_state", "set_blocked", "set_mobile_only", "set_gate"),
            "forcedark" to setOf("status", "set_enabled", "set_forced", "restart_app", "is_active"),
            "installer" to setOf("load_options", "save_options", "list_users", "consume_pending_launch", "stage_uris", "inspect", "start_shizuku", "start_install", "install_status", "cancel_install", "open_app"),
            "logcat" to setOf("app_entries", "app_pull_spool", "app_export", "app_share", "app_clear", "capture_start", "capture_stop", "capture_state", "clear_stop_reason", "sessions", "session_read", "session_share", "session_delete", "list_capture_apps"),
            "mergesplits" to setOf("inspect_bundle", "merge"),
            "monet" to setOf("read_setting", "preview_styles", "wallpaper_seed", "apply_preset", "apply_wallpaper"),
            "pins" to setOf("all", "toggle", "clear"),
            "power.actions" to setOf("reboot", "shutdown", "screen_off"),
            "power.thermal" to setOf("read_telemetry", "apply_mode", "apply_sconfig"),
            "prefs" to setOf("get_bool", "put_bool", "get_str", "put_str", "get_json", "put_json", "delete", "keys"),
            "quicktiles" to setOf("list_app_tiles", "set_tile_enabled"),
            "ringer" to setOf("status", "set_enabled", "is_supported", "is_active"),
            "rotation" to setOf("status", "set_enabled", "set_mode", "is_supported", "is_active"),
            "shell" to setOf("init_session", "poll", "submit", "stop", "clear_output", "suggestions", "insert_suggestion", "library_search"),
            "wifi" to setOf("list_networks", "connect", "forget", "forget_all", "suggested_backup_name", "export_backup", "import_backup"),
        )

    private fun luaQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun assertSuitePasses(extensionId: String) {
        val result = runSuite(extensionId)
        if (result.failed > 0 || result.passed == 0) {
            val details =
                result.cases
                    .filter { !it.ok }
                    .joinToString("\n") { "  FAIL ${it.name}: ${it.error}" }
            fail("Lua tests failed for '$extensionId' (passed=${result.passed}, failed=${result.failed}):\n$details")
        }
    }
}
