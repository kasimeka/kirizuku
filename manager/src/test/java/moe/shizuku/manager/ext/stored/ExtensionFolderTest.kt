package moe.shizuku.manager.ext.stored

import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionFolderTest {
    @get:Rule val temporary = TemporaryFolder()

    private val folder by lazy { ExtensionFolder(temporary.root) }

    private object Broken : InputStream() {
        private var given = 0

        override fun read(): Int = if (given++ < 3) 1 else throw IOException("cut off")
    }

    private fun write(name: String, text: String) = folder.write(name, text.byteInputStream())

    private fun texts() = folder.list().map { it.name to it.readText() }

    @Test
    fun `lists by name from the last, each as it was last written`() {
        write("a", "1")
        write("b", "2")
        write("a", "3")
        assertEquals(listOf("b" to "2", "a" to "3"), texts())
    }

    @Test
    fun `one that breaks off leaves the old one and nothing else`() {
        write("a", "1")
        assertThrows(IOException::class.java) { folder.write("a", Broken) }
        assertEquals(listOf("a" to "1"), texts())
        assertEquals(1, temporary.root.list()?.size)
    }

    @Test
    fun `a name reaches nothing outside the folder`() {
        listOf("", " ", ".", "..", ".hidden", "a/b", "../a", "a\u0000").forEach { name ->
            assertThrows(name, IllegalArgumentException::class.java) { write(name, "x") }
        }
        temporary.root.parentFile?.let { assertNull(folder.find("../${it.name}")) }
    }
}
