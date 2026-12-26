package moe.shizuku.manager.ext.store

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
            """.trimIndent()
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
                  "description": "Block network access",
                  "asset": "firewall.zip",
                  "default_installed": true
                },
                {
                  "id": "shell",
                  "name": "Shell",
                  "version": "1.0.2",
                  "description": "Interactive shell",
                  "default_installed": false
                }
              ]
            }
            """.trimIndent()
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
    fun `parseRelease captures changelog and matches preferred zip or lua asset ignoring kiriext`() {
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
                """.trimIndent()
            )
        assertEquals("- Made shell optional\n- Bug fixes", zipRelease.body)
        assertEquals("shell.zip", zipRelease.assetFor("shell.zip")?.name)
        assertEquals("firewall.zip", zipRelease.installableAsset?.name)

        val onlyKiriext =
            ExtensionCatalog.parseRelease(
                """
                {
                  "tag_name": "v1.0.0",
                  "assets": [
                    { "name": "legacy.kiriext", "browser_download_url": "https://example.com/legacy.kiriext" }
                  ]
                }
                """.trimIndent()
            )
        assertNull(onlyKiriext.installableAsset)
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
                    api = 1,
                    minSdk = 24,
                    entry = "init.lua",
                    capabilities = emptySet(),
                    hooks = ExtensionHooks(),
                ),
            source = ExtensionSource.BuiltIn("extensions/$id"),
            enabled = true,
            sourceRepo = "alice/extensions",
        )

    @Test
    fun `updates are the newer modules that this app can run`() {
        val repo = ExtensionRepo(fullName = "alice/extensions")
        val newerApi = ExtensionManifest.CURRENT_API_VERSION + 1
        val index =
            ExtensionCatalog.parseIndexJson(
                """
                {
                  "modules": [
                    { "id": "files", "version": "2.1.0", "api": ${ExtensionManifest.CURRENT_API_VERSION} },
                    { "id": "shell", "version": "3.0.0", "api": $newerApi },
                    { "id": "power", "version": "1.0.0" }
                  ]
                }
                """.trimIndent(),
                repo,
            )
        val release =
            ExtensionRelease(
                tag = "v9.9.9",
                body = "- Plain rows",
                assets = listOf("files", "shell", "power").map { ExtensionReleaseAsset("$it.zip", "https://example.com/$it") },
            )
        val modules = listOf(installed("files", "2.0.4"), installed("shell", "1.0.0"), installed("power", "1.0.0"))

        val updates = ExtensionCatalog.updatesIn(release, index, repo.fullName, modules)

        assertEquals(listOf("files"), updates.map { it.extension.manifest.id.value })
        assertEquals("2.1.0", updates.single().latestVersion)
        assertEquals("- Plain rows", updates.single().changelog)
    }
}
