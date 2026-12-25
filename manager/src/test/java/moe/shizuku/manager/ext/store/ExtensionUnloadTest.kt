package moe.shizuku.manager.ext.store

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ensures disabled extension modules are completely excluded from loading/running. */
class ExtensionUnloadTest {
    @Test
    fun `disabled extension metadata round trips through manifest model`() {
        val parsed =
            (ManifestLoader.load(
                """
                return {
                  id = "unload_demo",
                  name = "Unload Demo",
                  version = "1.2.3",
                  description = "desc",
                  icon = "outlined.widgets",
                  api = 1,
                  min_sdk = 1,
                  capabilities = { "prefs" },
                  hooks = { is_active = true },
                }
                """.trimIndent()
            ) as ManifestResult.Ok)
                .manifest
        val disabled =
            InstalledExtension(
                manifest = parsed.copy(minSdk = 0),
                builtIn = true,
                enabled = false,
                directory = null,
                assetPrefix = "extensions/unload_demo",
            )
        val item = ExtensionToolboxItem(disabled)
        assertFalse(item.extension.enabled)
        assertFalse(item.isActive())
        assertTrue(item.isSupported())
        assertEquals("ext:unload_demo", item.route)
        assertEquals(requireNotNull(ExtensionId.parse("unload_demo")), disabled.manifest.id)
        assertEquals(ExtensionManifest.DEFAULT_ENTRY, disabled.manifest.entry)

        val tooNew =
            InstalledExtension(
                manifest = parsed.copy(minSdk = 99),
                builtIn = true,
                enabled = false,
                directory = null,
                assetPrefix = "extensions/unload_demo",
            )
        assertFalse(ExtensionToolboxItem(tooNew).isSupported())
    }
}
