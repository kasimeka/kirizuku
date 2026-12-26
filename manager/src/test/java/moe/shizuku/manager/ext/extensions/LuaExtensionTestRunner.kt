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
