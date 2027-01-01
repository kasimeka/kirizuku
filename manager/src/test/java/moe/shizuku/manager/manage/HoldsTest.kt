package moe.shizuku.manager.manage

import moe.shizuku.manager.ext.manifest.ExtensionId
import org.junit.Assert.assertEquals
import org.junit.Test

class HoldsTest {
    private val firewall = requireNotNull(ExtensionId.parse("firewall"))
    private val vpn = requireNotNull(ExtensionId.parse("vpn"))
    private val afterRestart = Holds(setOf(firewall, vpn), emptySet())

    @Test
    fun `the phone waits until every extension is ready`() {
        val one = afterRestart.withReady(firewall)
        assertEquals(setOf(vpn), one.waitingFor)
        assertEquals(emptySet<ExtensionId>(), one.withReady(vpn).waitingFor)
    }

    @Test
    fun `an extension without a hold lets nobody online`() {
        val held = Holds(setOf(vpn), emptySet())
        assertEquals(held, held.withReady(firewall))
    }

    @Test
    fun `a new hold counts from the next restart`() {
        assertEquals(setOf(vpn), Holds(setOf(vpn), emptySet()).with(firewall).waitingFor)
    }

    @Test
    fun `setting a hold again does not make it ready`() {
        assertEquals(afterRestart, afterRestart.with(firewall))
    }

    @Test
    fun `the phone no longer waits for an extension that gave its hold up`() {
        assertEquals(setOf(vpn), afterRestart.only { it != firewall }.waitingFor)
    }
}
