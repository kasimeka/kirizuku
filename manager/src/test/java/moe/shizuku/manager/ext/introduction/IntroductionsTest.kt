package moe.shizuku.manager.ext.introduction

import java.io.File
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionSource
import moe.shizuku.manager.ext.store.InstalledExtension
import org.junit.Assert.assertEquals
import org.junit.Test

class IntroductionsTest {
    private val manifest =
        ExtensionManifest(
            id = checkNotNull(ExtensionId.parse("notes")),
            name = "Notes",
            version = "1.0.0",
            description = "",
            icon = "outlined.extension",
            minSdk = 30,
            entry = "init.lua",
            capabilities = emptySet(),
            hooks = ExtensionHooks(),
            introduction = listOf("Keeps notes."),
        )
    private val builtIn = InstalledExtension(manifest, ExtensionSource.BuiltIn("extensions/notes"), enabled = false)

    private fun InstalledExtension.isDue(isKnown: Boolean = false) = Introductions.isDue(this, isKnown)

    @Test
    fun `a built-in one that is off and has something to say is introduced`() {
        assertEquals(true, builtIn.isDue())
        assertEquals(false, builtIn.copy(manifest = manifest.copy(introduction = emptyList())).isDue())
    }

    @Test
    fun `one that the user knows is not`() {
        assertEquals(false, builtIn.isDue(isKnown = true))
        assertEquals(false, builtIn.copy(enabled = true).isDue())
        assertEquals(false, builtIn.copy(hidden = true).isDue())
    }

    @Test
    fun `one that was updated while it was off still is`() {
        assertEquals(true, builtIn.copy(source = ExtensionSource.User(File("notes"))).isDue())
    }
}
