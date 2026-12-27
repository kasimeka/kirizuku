package moe.shizuku.manager.ext.extensions

import java.io.File
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asMapOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A missing text only shows once its screen does, so the tables are held against the code and each other here. */
class ExtensionStringsTest {
    private val withStrings =
        LuaExtensionTestRunner.listExtensions().mapNotNull { extension ->
            listOf("strings", "src/strings")
                .map { File(extension, it) }
                .firstOrNull(File::isDirectory)
                ?.let { extension to it }
        }
    private val lookup = Regex("(?<![\\w.:])t\\(\\s*\"(\\w+)\"\\s*[,)]")
    private val placeholder = Regex("\\{\\d+\\}")

    private fun texts(file: File): Map<String, LuaValue> =
        LuaVm(VmLimits.SCREEN_UI).use { vm ->
            check(vm.loadChunk(file.name, "function read()\n${file.readText()}\nend") is LuaResult.Ok)
            (vm.call("read") as LuaResult.Ok).value.asMapOrNull().orEmpty()
        }

    private fun forms(text: LuaValue): List<String> =
        when (text) {
            is LuaValue.Str -> listOf(text.value)
            is LuaValue.MapVal -> text.entries.values.flatMap(::forms)
            else -> error("not a text: $text")
        }

    private fun placeholders(text: LuaValue): Set<String> =
        forms(text).flatMap { form -> placeholder.findAll(form).map { it.value } }.toSet()

    @Test
    fun `every text the code asks for by name is in the English table`() {
        assertTrue(withStrings.isNotEmpty())
        for ((extension, strings) in withStrings) {
            val asked =
                extension
                    .walkTopDown()
                    .filter { it.extension == "lua" && it.name != "test.lua" }
                    .flatMap { file -> lookup.findAll(file.readText()).map { it.groupValues[1] } }
                    .toSet()
            assertEquals(extension.name, emptySet<String>(), asked - texts(File(strings, "en.lua")).keys)
        }
    }

    @Test
    fun `a translation has only texts that exist, with the same places to fill in`() {
        for ((extension, strings) in withStrings) {
            val english = texts(File(strings, "en.lua"))
            for (file in strings.listFiles().orEmpty()) {
                for ((key, text) in texts(file)) {
                    val original = requireNotNull(english[key]) { "${extension.name}: '$key' is only in ${file.name}" }
                    assertEquals("${extension.name}/${file.name} $key", placeholders(original), placeholders(text))
                }
            }
        }
    }
}
