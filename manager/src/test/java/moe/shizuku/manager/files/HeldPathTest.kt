package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HeldPathTest {
    private sealed interface Entry

    private data object Plain : Entry

    private data class Linked(val link: PathStep.Link) : Entry

    /** A device that is the paths in [entries]; every folder above one of them is there too. */
    private class Device(private val entries: Map<String, Entry>) {
        var open = 0

        inner class Step(val path: String) : PathStep {
            init {
                open++
            }

            override val link = (entries[path] as? Linked)?.link

            override fun child(name: String): Step {
                val child = FsPath.normalize("$path/$name")
                check(entries.keys.any { it == child || it.startsWith("$child/") } || child == "/") { "no $child" }
                return Step(child)
            }

            override fun close() {
                open--
            }
        }

        fun walk(path: String): String = (walkTo(path) { Step("/") } as Step).use { it.path }
    }

    private fun system(target: String) = Linked(PathStep.Link(target, isSafe = true))

    private fun app(target: String) = Linked(PathStep.Link(target, isSafe = false))

    private val device =
        Device(
            mapOf(
                "/sdcard" to system("/storage/self/primary"),
                "/storage/self/primary" to system("/storage/emulated/0"),
                "/storage/emulated/0/a.txt" to Plain,
                "/data/adb/kirizuku.json" to Plain,
                "/data/data/app/files/link" to app("/data/adb/kirizuku.json"),
                "/data/data/app/folder" to app("/data/adb"),
                "/data/data/app/files/plain" to Plain,
                "/loop" to system("/loop"),
            )
        )

    @Test
    fun `the system's own links are followed`() {
        assertEquals("/storage/emulated/0/a.txt", device.walk("/sdcard/a.txt"))
        assertEquals("/data/data/app/files/plain", device.walk("//data/./data/app/files/../files/plain"))
        assertEquals("/", device.walk("/"))
    }

    @Test
    fun `a link that an app made leads no change anywhere`() {
        for (path in listOf("/data/data/app/files/link", "/data/data/app/folder/kirizuku.json")) {
            val _ = assertThrows(path, SecurityException::class.java) { device.walk(path) }
        }
    }

    @Test
    fun `links that lead to themselves end the walk`() {
        val _ = assertThrows(IllegalStateException::class.java) { device.walk("/loop") }
    }

    @Test
    fun `nothing stays open, however the walk ends`() {
        for (path in listOf("/sdcard/a.txt", "/data/data/app/folder/x", "/loop", "/nowhere/a")) {
            val _ = runCatching { device.walk(path) }
            assertEquals(path, 0, device.open)
        }
    }
}
