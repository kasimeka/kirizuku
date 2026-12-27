package moe.shizuku.manager.ext.store

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Extensions that follow their repository's default branch. */
class ExtensionHeadTest {
    private val files =
        mapOf(
            "README.md" to "r1",
            "extensions/power/manifest.lua" to "m1",
            "extensions/power/init.lua" to "i1",
            "extensions/power/test.lua" to "t1",
            "extensions/shell/manifest.lua" to "m2",
            "lib/ui.lua" to "l1",
        )

    private val commits =
        checkNotNull(
            HeadCommits.parse(
                """[ { "sha": "ccc", "commit": { "message": "Third\n\nmore" } },
                { "sha": "bbb", "commit": { "message": "Second" } },
                { "sha": "aaa", "commit": { "message": "First" } } ]"""
            )
        )

    private fun installed(id: String, track: ExtensionTrack) =
        InstalledExtension(
            manifest =
                ExtensionManifest(
                    id = requireNotNull(ExtensionId.parse(id)),
                    name = id,
                    version = "1.0.0",
                    description = "",
                    icon = "",
                    minSdk = 24,
                    entry = "init.lua",
                    capabilities = emptySet(),
                    hooks = ExtensionHooks(),
                ),
            source = ExtensionSource.BuiltIn("extensions/$id"),
            enabled = true,
            track = track,
        )

    @Test
    fun `only a change to the extension's own files is an update`() {
        val place = ExtensionPlace.Module("power")
        val before = HeadTree(files).revisionOf(place)
        fun changed(path: String) = HeadTree(files + (path to "other")).revisionOf(place)
        listOf("README.md", "extensions/power/test.lua", "extensions/shell/manifest.lua").forEach {
            assertEquals(it, before, changed(it))
        }
        listOf("extensions/power/init.lua", "lib/ui.lua").forEach { assertNotEquals(it, before, changed(it)) }
    }

    @Test
    fun `an extension is found in its folder, or else at the root`() {
        assertEquals(ExtensionPlace.Module("power"), HeadTree(files).placeOf("power"))
        assertNull(HeadTree(files).placeOf("files"))
        assertEquals(ExtensionPlace.Root, HeadTree(mapOf("manifest.lua" to "m")).placeOf("files"))
    }

    @Test
    fun `an update says what was done since the commit that is installed`() {
        val tree = HeadTree(files)
        val current = tree.revisionOf(ExtensionPlace.Module("power"))
        fun updates(revision: String) =
            ExtensionCatalog.headUpdates(
                "a/b",
                commits,
                tree,
                listOf(installed("power", ExtensionTrack.Head("aaa", revision))),
            )
        assertEquals(emptyList<ExtensionUpdate>(), updates(current))
        val update = updates("older").single()
        assertEquals("- Third\n- Second", update.changelog)
        assertEquals("aaa" to "ccc", update.currentVersion to update.latestVersion)
        assertEquals(
            ExtensionPackage.Head("a/b", ExtensionPlace.Module("power"), ExtensionTrack.Head("ccc", current)),
            update.source,
        )
    }

    @Test
    fun `a list of files that GitHub cut short is not taken for all of them`() {
        assertNull(HeadTree.parse("""{ "truncated": true, "tree": [] }"""))
    }

    @Test
    fun `a package has the extension's files and the shared ones, without tests`() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            for ((path, content) in files) {
                zip.putNextEntry(ZipEntry("b-ccc/$path"))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        val packed = packageFrom(archive.toByteArray().inputStream(), ExtensionPlace.Module("power"))
        val found =
            ZipInputStream(packed.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().decodeToString() }
            }
        assertEquals(mapOf("manifest.lua" to "m1", "init.lua" to "i1", "lib/ui.lua" to "l1"), found)
    }
}
