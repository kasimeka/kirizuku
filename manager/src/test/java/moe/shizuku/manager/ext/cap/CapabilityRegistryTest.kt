package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Test

class CapabilityRegistryTest {

    private val registry =
        CapabilityRegistry(
            listOf(
                object : CapabilityProvider {
                    override val capability: Capability? = null
                    override val sliceName: String = "core"

                    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue = LuaValue.Str("core:$method")
                },
                object : CapabilityProvider {
                    override val capability: Capability = Capability.POWER_ACTIONS
                    override val sliceName: String = "power.actions"

                    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue = LuaValue.Bool(true)
                },
            )
        )

    private val id = ExtensionId.parse("test_ext")!!

    @Test
    fun `always allows core slice`() {
        val ctx = CallContext(extensionId = id, granted = emptySet())
        assertEquals(LuaValue.Str("core:ping"), registry.invoke(ctx, "core", "ping", LuaValue.Nil))
    }

    @Test
    fun `allows granted capability`() {
        val ctx = CallContext(extensionId = id, granted = setOf(Capability.POWER_ACTIONS))
        assertEquals(LuaValue.Bool(true), registry.invoke(ctx, "power.actions", "screen_off", LuaValue.Nil))
    }

    @Test(expected = SecurityException::class)
    fun `denies ungranted capability`() {
        val ctx = CallContext(extensionId = id, granted = emptySet())
        registry.invoke(ctx, "power.actions", "reboot", LuaValue.Nil)
    }

    @Test(expected = SecurityException::class)
    fun `rejects unknown slice`() {
        val ctx = CallContext(extensionId = id, granted = setOf(Capability.SHELL))
        registry.invoke(ctx, "shell", "exec", LuaValue.Nil)
    }
}
