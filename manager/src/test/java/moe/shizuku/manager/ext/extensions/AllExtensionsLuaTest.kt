package moe.shizuku.manager.ext.extensions

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs each extension's `test.lua` suite inside `kirizuku-extensions-api`'s real Lua VM. */
class AllExtensionsLuaTest {
    @Test
    fun `every extension has a lua suite that passes`() {
        val extensions = LuaExtensionTestRunner.listExtensions()

        assertEquals(emptyList<File>(), extensions.filterNot { File(it, "test.lua").isFile })
        extensions.forEach(LuaExtensionTestRunner::assertSuitePasses)
    }
}
