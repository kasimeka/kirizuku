package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.extensions.ExtensionTestHarness
import moe.shizuku.manager.ext.extensions.LuaExtensionTestRunner
import org.junit.Assert.assertEquals
import org.junit.Test

/** A capability without a text of the app would be shown in English to everyone. */
class CapabilityTextTest {
    @Test
    fun `whatever a bundled extension asks for has a translated text`() {
        val asked =
            LuaExtensionTestRunner.listExtensions()
                .flatMap { ExtensionTestHarness.loadManifest(it.name).capabilities }
                .toSet()

        assertEquals(emptySet<Capability>(), asked - CAPABILITY_TEXTS.keys)
    }
}
