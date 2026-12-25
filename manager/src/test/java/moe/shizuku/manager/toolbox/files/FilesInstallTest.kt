package moe.shizuku.manager.toolbox.files

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesInstallTest {

    private val accepts: (String) -> Boolean = { name ->
        name.substringAfterLast('.', missingDelimiterValue = "").lowercase() in setOf("apk", "apks", "apkm", "xapk")
    }

    @Test
    fun `a selection of only packages offers Install`() {
        assertTrue(offersInstall(listOf(file("one.apk"), file("two.apks")), accepts))
        assertTrue(offersInstall(listOf(file("app.xapk")), accepts))
    }

    @Test
    fun `a mixed selection does not offer Install`() {
        assertFalse(offersInstall(listOf(file("one.apk"), file("notes.txt")), accepts))
        assertFalse(offersInstall(listOf(folder("Download")), accepts))
        assertFalse(offersInstall(emptyList(), accepts))
    }

    @Test
    fun `jar and aab are not installer packages`() {
        assertFalse(offersInstall(listOf(file("mod.jar")), accepts))
        assertFalse(offersInstall(listOf(file("app.aab")), accepts))
    }
}

private fun file(name: String) = FilesPick(name = name, directory = false)

private fun folder(name: String) = FilesPick(name = name, directory = true)
