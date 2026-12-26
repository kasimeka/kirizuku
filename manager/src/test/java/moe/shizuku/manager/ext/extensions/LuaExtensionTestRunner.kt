package moe.shizuku.manager.ext.extensions

import java.io.File
import moe.shizuku.manager.ext.test.LuaTestRunner
import org.junit.Assert.fail

/** Thin manager adapter delegating Lua extension test execution to [LuaTestRunner] in `kirizuku-extensions-api`. */
internal object LuaExtensionTestRunner {
    private val repoExtRoot: File by lazy {
        val candidates =
            listOf(
                File("../../kirizuku-extensions"),
                File("../kirizuku-extensions"),
                File("/data/data/com.termux/files/home/kirizuku-extensions"),
            )
        candidates.firstOrNull { File(it, "extensions").isDirectory }
            ?: error("Could not locate kirizuku-extensions/extensions")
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
            "core" to setOf("toast", "shizuku_status", "clipboard_copy", "clipboard_read", "read_uri", "write_uri", "json_encode", "json_decode", "sleep", "i18n", "i18n_plural"),
            "device.info" to setOf("snapshot"),
            "display" to setOf("read", "set_size", "reset_size", "set_density", "reset_density", "set_min_refresh", "reset_min_refresh", "set_max_refresh", "reset_max_refresh"),
            "files_read" to setOf("is_available", "storages", "list", "names", "stat", "preview", "read_text", "archive_list", "open_with", "accepts_install", "open_installer"),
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

    fun hasTestFile(extensionId: String): Boolean = File(repoExtRoot, "extensions/$extensionId/test.lua").isFile

    fun listExtensionIds(): List<String> =
        LuaTestRunner.discoverExtensions(File(repoExtRoot, "extensions")).map { it.name }

    fun assertSuitePasses(extensionId: String) {
        val result =
            LuaTestRunner.runDirectory(
                extensionDir = File(repoExtRoot, "extensions/$extensionId"),
                libDir = File(repoExtRoot, "lib"),
                contracts = CAPABILITY_CONTRACTS,
                preludeSource = ExtensionTestHarness.prelude,
                testLibSource = ExtensionTestHarness.testLib,
            )
        if (!result.allPassed) {
            fail(
                "Lua tests failed for '$extensionId' (passed=${result.passed}, failed=${result.failed}):\n" +
                    result.formatFailureSummary()
            )
        }
    }
}
