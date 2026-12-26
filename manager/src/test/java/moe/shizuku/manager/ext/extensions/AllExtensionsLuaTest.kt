package moe.shizuku.manager.ext.extensions

import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs each extension's `test.lua` suite inside `kirizuku-extensions-api`'s real Lua VM. */
class AllExtensionsLuaTest {
    @Test
    fun `files extension lua unit and lifecycle tests pass`() {
        assertTrue("expected extensions/files/test.lua", LuaExtensionTestRunner.hasTestFile("files"))
        LuaExtensionTestRunner.assertSuitePasses("files")
    }

    @Test
    fun `all other extension lua suites pass`() {
        val ids = LuaExtensionTestRunner.listExtensionIds().filter { it != "files" && LuaExtensionTestRunner.hasTestFile(it) }
        for (id in ids) {
            LuaExtensionTestRunner.assertSuitePasses(id)
        }
    }
}
