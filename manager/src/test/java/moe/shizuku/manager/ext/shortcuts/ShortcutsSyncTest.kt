package moe.shizuku.manager.ext.shortcuts

import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.utils.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutsSyncTest {
    private val action = SystemAction.SCREENSHOT
    private val stored = FakePreferences()

    /** A phone's one delay, behind the commands that read and change it. */
    private class Phone(private val isWritable: Boolean) : Shell {
        var delay = "null"

        override fun output(command: String): String = delay

        override fun ok(command: String): Boolean {
            if (isWritable) delay = if (" delete " in command) "null" else command.substringAfterLast(' ')
            return isWritable
        }
    }

    @Test
    fun `the delay is set while the buttons are taken and gone afterwards`() {
        val phone = Phone(isWritable = true)

        sync(action, isTaken = true, stored, phone)
        assertEquals("3000", phone.delay)
        assertTrue(action.key in stored)

        sync(action, isTaken = false, stored, phone)
        assertEquals("null", phone.delay)
        assertFalse(action.key in stored)
    }

    @Test
    fun `a delay of the user's own comes back`() {
        val phone = Phone(isWritable = true).apply { delay = "800" }

        sync(action, isTaken = true, stored, phone)
        sync(action, isTaken = false, stored, phone)

        assertEquals("800", phone.delay)
    }

    @Test
    fun `nothing is remembered on a phone that refuses`() {
        sync(action, isTaken = true, stored, Phone(isWritable = false))

        assertFalse(action.key in stored)
    }
}
