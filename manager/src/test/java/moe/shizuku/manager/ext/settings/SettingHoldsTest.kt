package moe.shizuku.manager.ext.settings

import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ListedUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingHoldsTest {
    private val timeout = setting("system/screen_off_timeout")
    private val scale = setting("system/font_scale")
    private val first = id("first")
    private val second = id("second")

    private fun setting(name: String) = requireNotNull(AndroidSetting.parse(name))

    private fun id(name: String) = requireNotNull(ExtensionId.parse(name))

    @Test
    fun `a list allows what it says and no more`() {
        val listed = SettingRight.Listed(mapOf(timeout to ListedUse.CHANGE, scale to ListedUse.READ))
        assertNull(listed.refusalOf(timeout, ListedUse.CHANGE))
        assertNull("changing includes reading", listed.refusalOf(timeout, ListedUse.READ))
        assertNull(listed.refusalOf(scale, ListedUse.READ))
        assertEquals(SettingRefusal.NOT_LISTED, listed.refusalOf(scale, ListedUse.CHANGE))
        assertEquals(SettingRefusal.NOT_LISTED, listed.refusalOf(setting("global/zen_mode"), ListedUse.READ))
    }

    @Test
    fun `a protected setting can be read but never changed`() {
        val debugging = setting("global/adb_enabled")
        assertNull(SettingRight.Any.refusalOf(debugging, ListedUse.READ))
        assertEquals(SettingRefusal.PROTECTED, SettingRight.Any.refusalOf(debugging, ListedUse.CHANGE))
    }

    @Test
    fun `whoever changed a setting first has it until they give it back`() {
        val hold = Hold(first, before = "30", written = "60")
        assertEquals(hold, mapOf(timeout to hold).heldByAnother(setOf(scale, timeout), second))
        assertNull("its own", mapOf(timeout to hold).heldByAnother(setOf(timeout), first))
        assertNull("another setting", mapOf(timeout to hold).heldByAnother(setOf(scale), second))
        assertNull("given back", mapOf(timeout to hold.copy(isReleasing = true)).heldByAnother(setOf(timeout), second))
    }

    @Test
    fun `an extension that was turned off meanwhile changes nothing`() {
        val held = mapOf(timeout to Hold(first, before = "30", written = "60"))
        assertEquals(Written.TurnedOff, held.refusal(setOf(scale), second, isEnabled = false))
        assertEquals(Written.InUse(first), held.refusal(setOf(timeout), second, isEnabled = true))
        assertNull(held.refusal(setOf(scale), second, isEnabled = true))
    }

    @Test
    fun `a second change still goes back to what was there before the first`() {
        val hold = null.next(first, current = "30", value = "60").next(first, current = "60", value = "90")
        assertEquals(Hold(first, before = "30", written = "90"), hold)
        assertEquals(Undo.PutBack("30"), hold.undo("90"))
    }

    @Test
    fun `what something else wrote between two changes is what goes back`() =
        assertEquals(
            Undo.PutBack("45"),
            Hold(first, before = "30", written = "60").next(first, current = "45", value = "90").undo("90"),
        )

    @Test
    fun `a setting that something else changed since stays as it is`() =
        assertEquals(Undo.Leave, Hold(first, before = "30", written = "60").undo("45"))

    @Test
    fun `a setting that was not there goes away again`() =
        assertEquals(Undo.PutBack(null), null.next(first, current = null, value = "60").undo("60"))

    @Test
    fun `an extension that takes over a setting before its undo gives back the original`() {
        val left = Hold(first, before = "30", written = "60", isReleasing = true)
        assertEquals(Hold(second, before = "30", written = "90"), left.next(second, current = "60", value = "90"))
    }

    @Test
    fun `a hold is stored and read back`() =
        listOf(
                Hold(first, before = null, written = ""),
                Hold(first, before = "a", written = null),
                Hold(first, before = "a\n'b", written = "c", isReleasing = true),
            )
            .forEach { assertEquals(it, holdOf(it.stored())) }

    @Test
    fun `only what was known before and differs is a change`() =
        assertEquals(
            listOf(SettingChange(timeout, value = null, previous = "30")),
            changes(before = mapOf(timeout to "30"), now = mapOf(timeout to null, scale to "1.3")),
        )

    @Test
    fun `what is watched is stored and read back`() =
        listOf(Watched.Listed, Watched.Chosen(setOf(timeout, scale))).forEach {
            assertEquals(it, watchedOf(it.stored()))
        }

    @Test
    fun `the shell's answer is told from a setting that is not there and from no answer`() {
        assertEquals(Reading.Known("a\nb"), shellReading("YQpiCg=="))
        assertEquals(Reading.Known(""), shellReading("Cg=="))
        assertEquals(Reading.Known(null), shellReading("bnVsbAo="))
        assertNull(shellReading(""))
    }

    @Test
    fun `no value gets out of its quotes`() = assertEquals("""'a'\''; reboot; '\''b'""", "a'; reboot; 'b".quoted())
}
