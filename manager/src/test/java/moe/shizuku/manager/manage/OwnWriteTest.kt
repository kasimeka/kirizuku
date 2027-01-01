package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.OwnWrite.Companion.OWN_CHANGE_MS_MAX
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnWriteTest {
    private fun afterChange(atMs: Long): Boolean? =
        OwnWrite().run {
            wrote(isOn = true, nowMs = 0)
            settingChanged(atMs)
            isOn
        }

    @Test
    fun `a change by somebody else makes the last write say nothing, its own echo does not`() {
        assertEquals(
            listOf(true, null),
            listOf(afterChange(OWN_CHANGE_MS_MAX), afterChange(OWN_CHANGE_MS_MAX + 1)),
        )
    }
}
