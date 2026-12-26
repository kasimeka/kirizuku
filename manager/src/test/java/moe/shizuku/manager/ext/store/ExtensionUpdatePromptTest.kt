package moe.shizuku.manager.ext.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionUpdatePromptTest {
    private val hour = 60 * 60 * 1000L
    private val now = 1_000 * hour

    @Test
    fun `a look is due the first time and then once an hour`() {
        assertTrue(ExtensionUpdatePrompt.isCheckDue(checkedAt = 0L, now = now))
        assertFalse(ExtensionUpdatePrompt.isCheckDue(checkedAt = now, now = now))
        assertFalse(ExtensionUpdatePrompt.isCheckDue(checkedAt = now - hour + 1, now = now))
        assertTrue(ExtensionUpdatePrompt.isCheckDue(checkedAt = now - hour, now = now))
    }

    @Test
    fun `a clock set back does not put the looks off`() {
        assertTrue(ExtensionUpdatePrompt.isCheckDue(checkedAt = now + 50 * hour, now = now))
    }
}
