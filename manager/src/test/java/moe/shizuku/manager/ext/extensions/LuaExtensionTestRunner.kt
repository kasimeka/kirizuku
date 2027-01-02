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

    fun listExtensions(): List<File> =
        LuaTestRunner.discoverExtensions(File(repoExtRoot, "extensions")) +
            ExtensionTestHarness.filesExtension +
            ExtensionTestHarness.appManagerExtension +
            ExtensionTestHarness.privacyManagerExtension

    fun assertSuitePasses(extension: File) {
        val result =
            LuaTestRunner.runDirectory(
                extensionDir = extension,
                libDir = File(repoExtRoot, "lib"),
                preludeSource = ExtensionTestHarness.prelude,
                testLibSource = ExtensionTestHarness.testLib,
            )
        if (!result.allPassed) {
            fail(
                "Lua tests failed for '${extension.name}' (passed=${result.passed}, failed=${result.failed}):\n" +
                    result.formatFailureSummary()
            )
        }
    }
}
