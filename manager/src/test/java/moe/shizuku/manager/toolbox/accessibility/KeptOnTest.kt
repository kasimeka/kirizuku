package moe.shizuku.manager.toolbox.accessibility

import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.ListedUse
import org.junit.Assert.assertEquals
import org.junit.Test

class KeptOnTest {
    private val reader = service("com.reader/.Service")
    private val macro = service("com.macro/.Service")
    private val none = emptySet<AccessibilityServiceId>()

    private fun service(name: String) = requireNotNull(AccessibilityServiceId.parse(name))

    private fun kept(
        vararg services: AccessibilityServiceId,
        scope: KeptScope = KeptScope.CHOSEN,
        onBoot: Boolean = true,
    ) = KeptOn(services.toSet(), scope, onBoot, boot = 7)

    @Test
    fun `a service that is off is not kept on`() =
        assertEquals(setOf(reader), keepable(setOf(reader, macro), on = setOf(reader), kept = null))

    @Test
    fun `a kept service that was just turned off is still kept on, if it is asked for`() {
        assertEquals(setOf(reader), keepable(setOf(reader), on = none, kept = kept(reader, macro)))
    }

    @Test
    fun `a list only covers what the manifest still marks as changed`() {
        val listed = kept(reader, macro, scope = KeptScope.LISTED)
        assertEquals(setOf(reader), listed.inForce(7, mapOf(reader to ListedUse.CHANGE, macro to ListedUse.READ)))
        assertEquals("needs no list", setOf(macro), kept(macro).inForce(7, emptyMap()))
    }

    @Test
    fun `without start on boot it ends with the boot`() {
        assertEquals(setOf(reader), kept(reader, onBoot = false).inForce(7, emptyMap()))
        assertEquals(none, kept(reader, onBoot = false).inForce(8, emptyMap()))
        assertEquals(setOf(reader), kept(reader).inForce(8, emptyMap()))
    }

    @Test
    fun `a service that is turned off is kept on by nobody`() =
        assertEquals(
            mapOf("one" to kept(macro), "two" to kept()),
            mapOf("one" to kept(reader, macro), "two" to kept(reader)).afterSwitch("one", reader, isOn = false),
        )

    @Test
    fun `a service that is turned on is kept on by the extension that does so and keeps on everything`() {
        val everything = kept(scope = KeptScope.EVERYTHING)
        assertEquals(
            mapOf("one" to everything.copy(services = setOf(reader)), "two" to everything),
            mapOf("one" to everything, "two" to everything).afterSwitch("one", reader, isOn = true),
        )
        assertEquals(mapOf("one" to kept()), mapOf("one" to kept()).afterSwitch("one", reader, isOn = true))
    }

    @Test
    fun `it is stored and read back`() =
        KeptScope.entries.forEach {
            val kept = kept(reader, macro, scope = it, onBoot = false)
            assertEquals(kept, keptOnOf(kept.stored()))
        }

    @Test
    fun `what kirizuku kept on before 2_9 carries over`() {
        assertEquals(
            kept(reader, macro, onBoot = false),
            keptBefore29("com.reader/com.reader.Service:com.macro/.Service", autoBoot = false, boot = 7),
        )
        assertEquals("on boot by default", kept(), keptBefore29(null, autoBoot = null, boot = 7))
    }
}
