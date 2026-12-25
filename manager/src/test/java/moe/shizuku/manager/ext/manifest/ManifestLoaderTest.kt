package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.cap.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestLoaderTest {

    @Test
    fun `parses valid manifest table`() {
        val result =
            ManifestLoader.load(
                """
                return {
                    id = "my_tool",
                    name = "My Tool",
                    version = "1.2.3",
                    description = "Example tool",
                    icon = "outlined.shield",
                    api = 1,
                    min_sdk = 30,
                    capabilities = { "power.actions", "prefs" },
                    hooks = { is_active = true, switch = true },
                }
                """.trimIndent()
            )
        assertTrue("expected Ok, got $result", result is ManifestResult.Ok)
        val manifest = (result as ManifestResult.Ok).manifest
        assertEquals("my_tool", manifest.id.value)
        assertEquals("My Tool", manifest.name)
        assertEquals("1.2.3", manifest.version)
        assertEquals(setOf(Capability.POWER_ACTIONS, Capability.PREFS), manifest.capabilities)
        assertTrue(manifest.hooks.isActive)
        assertTrue(manifest.hooks.switch)
    }

    @Test
    fun `extracts manifest from single-file extension`() {
        val result =
            ManifestLoader.load(
                """
                return {
                    manifest = {
                        id = "single_file",
                        name = "Single File",
                        version = "0.1.0",
                        api = 1,
                    },
                    init = function() return {} end,
                }
                """.trimIndent()
            )
        assertTrue("expected Ok, got $result", result is ManifestResult.Ok)
        assertEquals("single_file", (result as ManifestResult.Ok).manifest.id.value)
    }

    @Test
    fun `rejects invalid id api capability and traversal`() {
        assertTrue(ManifestLoader.load("""return { id = "../bad", name = "X", version = "1", api = 1 }""") is ManifestResult.Err)
        assertTrue(ManifestLoader.load("""return { id = "ok", name = "X", version = "1", api = 99 }""") is ManifestResult.Err)
        assertTrue(
            ManifestLoader.load("""return { id = "ok", name = "X", version = "1", api = 1, capabilities = { "nope" } }""")
                is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load("""return { id = "ok", name = "X", version = "1", api = 1, entry = "../evil.lua" }""")
                is ManifestResult.Err
        )
    }

    @Test
    fun `manifest VM blocks host calls`() {
        val result =
            ManifestLoader.load(
                """
                kiri._host_call("power.actions", "reboot", {})
                return { id = "ok", name = "X", version = "1", api = 1 }
                """.trimIndent()
            )
        assertTrue("expected Err, got $result", result is ManifestResult.Err)
        assertTrue((result as ManifestResult.Err).reason.contains("disabled"))
    }
}
