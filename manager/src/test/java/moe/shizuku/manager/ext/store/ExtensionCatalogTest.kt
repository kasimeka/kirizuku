package moe.shizuku.manager.ext.store

import java.io.File
import moe.shizuku.manager.ext.extensions.ExtensionTestHarness
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic unit tests for [ExtensionCatalog] JSON parsing, multi-module discovery, and version checks. */
class ExtensionCatalogTest {
    @Test
    fun `parseSearchResponse extracts repo metadata and drops blank names`() {
        val json =
            """
            {
              "items": [
                {
                  "full_name": "alice/my-ext",
                  "html_url": "https://github.com/alice/my-ext",
                  "description": "Cool extension",
                  "stargazers_count": 42,
                  "default_branch": "main",
                  "owner": { "login": "alice" }
                },
                {
                  "full_name": "",
                  "description": "invalid"
                }
              ]
            }
            """
                .trimIndent()
        val parsed = ExtensionCatalog.parseSearchResponse(json)
        assertEquals(1, parsed.size)
        assertEquals("alice/my-ext", parsed[0].fullName)
        assertEquals("my-ext", parsed[0].name)
        assertEquals("alice", parsed[0].ownerLogin)
        assertEquals(42, parsed[0].stars)
        assertEquals("Cool extension", parsed[0].description)
        assertEquals("main", parsed[0].defaultBranch)
    }

    @Test
    fun `parseIndexJson expands multiple modules from a single repository`() {
        val repo =
            ExtensionRepo(
                fullName = "kasimeka/kirizuku-extensions",
                htmlUrl = "https://github.com/kasimeka/kirizuku-extensions",
                stars = 12,
                ownerLogin = "kasimeka",
                defaultBranch = "main",
            )
        val index =
            """
            {
              "modules": [
                {
                  "id": "firewall",
                  "name": "Firewall",
                  "version": "1.1.0",
                  "api": 6,
                  "description": "Block network access",
                  "asset": "firewall.zip",
                  "default_installed": true
                },
                {
                  "id": "shell",
                  "name": "Shell",
                  "version": "1.0.2",
                  "api": 6,
                  "description": "Interactive shell",
                  "default_installed": false
                },
                { "id": "later", "version": "9.0.0", "api": 7 },
                { "id": "early", "version": "1.0.0" }
              ]
            }
            """
                .trimIndent()
        val entries = ExtensionCatalog.parseIndexJson(index, repo)
        assertEquals(2, entries.size)
        assertEquals("firewall", entries[0].moduleId)
        assertEquals("firewall.zip", entries[0].assetName)
        assertTrue(entries[0].defaultInstalled)
        assertEquals("shell", entries[1].moduleId)
        assertEquals("shell.zip", entries[1].assetName)
        assertFalse(entries[1].defaultInstalled)
        assertEquals(12, entries[1].stars)
    }

    @Test
    fun `mergeRepos deduplicates case-insensitively and prefers searched stars`() {
        val seed = ExtensionRepo(fullName = "kasimeka/kirizuku-extensions", stars = 0)
        val searched = ExtensionRepo(fullName = "Kasimeka/kirizuku-extensions", stars = 17)
        val second = ExtensionRepo(fullName = "bob/other", stars = 5)
        val merged = ExtensionCatalog.mergeRepos(listOf(listOf(seed), listOf(searched, second)))
        assertEquals(listOf(searched, second), merged)
    }

    @Test
    fun `parseRelease captures changelog and matches the package asked for, or the first one there is`() {
        val zipRelease =
            ExtensionCatalog.parseRelease(
                """
                {
                  "tag_name": "v1.2.0",
                  "body": "- Made shell optional\n- Bug fixes",
                  "assets": [
                    { "name": "demo.kiriext", "browser_download_url": "https://example.com/demo.kiriext" },
                    { "name": "firewall.zip", "browser_download_url": "https://example.com/firewall.zip" },
                    { "name": "shell.zip", "browser_download_url": "https://example.com/shell.zip" }
                  ]
                }
                """
                    .trimIndent()
            )
        assertEquals("- Made shell optional\n- Bug fixes", zipRelease.body)
        assertEquals("shell.zip", zipRelease.assetFor("shell.zip")?.name)
        assertEquals("firewall.zip", zipRelease.assetFor(null)?.name)
        assertNull(zipRelease.assetFor("gone.zip"))
        assertNull(zipRelease.assetFor("demo.kiriext"))

        val onlyKiriext =
            ExtensionCatalog.parseRelease(
                """
                {
                  "tag_name": "v1.0.0",
                  "assets": [
                    { "name": "legacy.kiriext", "browser_download_url": "https://example.com/legacy.kiriext" }
                  ]
                }
                """
                    .trimIndent()
            )
        assertNull(onlyKiriext.assetFor(null))
    }

    @Test
    fun `isNewerVersion compares semantic version tuples`() {
        assertTrue(ExtensionCatalog.isNewerVersion("1.1.0", "1.0.0"))
        assertTrue(ExtensionCatalog.isNewerVersion("v2.0", "1.9.9"))
        assertFalse(ExtensionCatalog.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(ExtensionCatalog.isNewerVersion("1.0.0", "1.0.1"))
    }

    private fun installed(id: String, version: String) =
        InstalledExtension(
            manifest =
                ExtensionManifest(
                    id = requireNotNull(ExtensionId.parse(id)),
                    name = id,
                    version = version,
                    description = "",
                    icon = "",
                    minSdk = 24,
                    entry = "init.lua",
                    capabilities = emptySet(),
                    hooks = ExtensionHooks(),
                ),
            source = ExtensionSource.BuiltIn("extensions/$id"),
            enabled = true,
        )

    private fun release(vararg assets: String) =
        ExtensionRelease(
            tag = "v9.9.9",
            body = "- Plain rows",
            assets = assets.map { ExtensionReleaseAsset(it, "https://example.com/$it") },
        )

    @Test
    fun `updates are the newer modules of the index that have a package`() {
        val index =
            ExtensionCatalog.parseIndexJson(
                """
                {
                  "modules": [
                    { "id": "files", "version": "2.1.0", "api": 6 },
                    { "id": "shell", "version": "3.0.0", "api": 6 },
                    { "id": "power", "version": "1.0.0", "api": 6 }
                  ]
                }
                """
                    .trimIndent(),
                ExtensionRepo(fullName = "alice/extensions"),
            )
        val modules =
            listOf(
                installed("files", "2.0.4"),
                installed("shell", "1.0.0"),
                installed("power", "1.0.0"),
                installed("dropped", "1.0.0"),
            )

        val updates =
            ExtensionCatalog.updatesIn(
                release("files.zip", "power.zip"),
                RepoIndex.Listed(index),
                "alice/extensions",
                modules,
            )

        assertEquals(listOf("files"), updates.map { it.extension.manifest.id.value })
        assertEquals("2.1.0", updates.single().latestVersion)
        assertEquals("- Plain rows", updates.single().changelog)
    }

    @Test
    fun `a repository that is one extension updates by its tag`() {
        val updates =
            ExtensionCatalog.updatesIn(
                release("note.txt", "demo.zip"),
                RepoIndex.Missing,
                "alice/demo",
                listOf(installed("demo", "1.0.0")),
            )
        assertEquals(
            listOf("9.9.9" to "demo.zip"),
            updates.map { it.latestVersion to (it.source as ExtensionPackage.Released).asset.name },
        )
    }

    @Test
    fun `several extensions of a repository without an index are not mistaken for its one package`() {
        val modules = listOf(installed("power", "1.0.0"), installed("files", "1.0.0"))
        val updates = ExtensionCatalog.updatesIn(release("power.zip"), RepoIndex.Missing, "alice/extensions", modules)
        assertEquals(emptyList<ExtensionUpdate>(), updates)
    }

    @Test
    fun `an index that did not load is not taken for a repository without one`() {
        fun indexIn(status: Int, body: String?) =
            ExtensionCatalog.indexIn(status, body, ExtensionRepo(fullName = "a/b"), emptyList())
        assertEquals(RepoIndex.Missing, indexIn(404, null))
        assertEquals(RepoIndex.Unread, indexIn(503, null))
        assertEquals(RepoIndex.Listed(emptyList()), indexIn(200, """{ "modules": [] }"""))
    }

    @Test
    fun `a module is named in the user's language`() {
        val index =
            """{ "modules": [ { "id": "power", "api": 6, "name": "Power", "description": "Reboot",
              "translations": { "zh-Hans": { "name": "电源", "description": "重启" } } } ] }"""
        fun names(vararg languages: String) =
            ExtensionCatalog.parseIndexJson(index, ExtensionRepo(fullName = "a/b"), languages.asList()).map {
                it.name to it.description
            }
        assertEquals(listOf("电源" to "重启"), names("zh-Hans-CN", "zh-CN", "zh-Hans", "zh"))
        assertEquals(listOf("Power" to "Reboot"), names("en-US", "en", "zh-Hans"))
    }

    private fun officialIndex(languages: List<String> = emptyList()): List<CatalogEntry> {
        val roots = listOf(File("../../kirizuku-extensions"), File("../kirizuku-extensions"))
        val root = roots.firstOrNull { it.isDirectory } ?: error("Could not locate kirizuku-extensions")
        val repo = ExtensionRepo(fullName = ExtensionCatalog.OFFICIAL_REPO)
        return ExtensionCatalog.parseIndexJson(File(root, "index.json").readText(), repo, languages)
    }

    /** The built-in extensions that each have a repository. */
    private fun ownEntries(languages: List<String> = emptyList()): List<CatalogEntry> =
        listOf("files", "app-manager").map { id ->
            val manifest = ExtensionTestHarness.extensionDir(id).resolve("manifest.lua").readText()
            val repo = ExtensionRepo(fullName = checkNotNull(ExtensionTestHarness.loadManifest(id).repo).value)
            checkNotNull(ExtensionCatalog.onlyEntry(repo, manifest, languages))
        }

    @Test
    fun `a repository that is one extension for another API is left out`() {
        val manifest = ExtensionTestHarness.filesExtension.resolve("manifest.lua").readText()
        val older = manifest.replace("api = 6", "api = 5")
        assertNull(ExtensionCatalog.onlyEntry(ExtensionRepo(fullName = "a/b"), older, emptyList()))
    }

    @Test
    fun `the built-in extensions are the ones the indexes name`() {
        val indexed = officialIndex() to ownEntries()
        assertEquals(13, indexed.first.size)
        assertEquals(listOf("files", "app-manager"), indexed.second.map { it.moduleId })
        assertEquals(indexed.first.map { "${it.moduleId}.zip" }, indexed.first.map { it.assetName })
        for (entry in indexed.first + indexed.second) {
            val manifest = ExtensionTestHarness.loadManifest(entry.moduleId)
            assertEquals(entry.version, manifest.version)
            assertEquals(entry.name to entry.description, manifest.name to manifest.description)
        }
    }

    @Test
    fun `an extension has the same Chinese name in its manifest and its index`() {
        val chinese = listOf("zh-Hans")
        for (entry in officialIndex(chinese) + ownEntries(chinese)) {
            val manifest = ExtensionTestHarness.loadManifest(entry.moduleId)
            assertEquals(setOf("zh-Hans"), manifest.translations.keys)
            val named = manifest.inFirstOf(chinese)
            assertEquals(entry.name to entry.description, named.name to named.description)
        }
    }
}
