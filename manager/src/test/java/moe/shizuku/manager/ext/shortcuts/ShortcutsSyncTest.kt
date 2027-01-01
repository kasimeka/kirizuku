package moe.shizuku.manager.ext.shortcuts

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.utils.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutsSyncTest {
    private val action = SystemAction.SCREENSHOT
    private val stored = FakePreferences()

    private companion object {
        const val WATCHED_MS = 300L
    }

    /** A phone's one delay, behind the commands that read and change it. */
    private class Phone(private val isWritable: Boolean, private val onPut: Phone.() -> Unit = {}) : Shell {
        var delay = "null"
        var puts = 0

        override fun output(command: String): String = delay

        override fun ok(command: String): Boolean {
            if (isWritable) delay = if (" delete " in command) "null" else command.substringAfterLast(' ')
            if (" put " in command) {
                puts += 1
                onPut()
            }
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
    fun `a delay that somebody else took away or replaced is set again, and theirs comes back`() {
        listOf("null", "700").forEach { theirs ->
            val phone = Phone(isWritable = true).apply { delay = "800" }
            sync(action, isTaken = true, stored, phone)
            phone.delay = theirs

            assertTrue(sync(action, isTaken = true, stored, phone) is SystemAction.Change.Wait)
            assertEquals("3000", phone.delay)
            sync(action, isTaken = false, stored, phone)

            assertEquals(theirs, phone.delay)
        }
    }

    /** How often the delay was set within a short while on [this] phone, which announces each change. */
    private fun Phone.putsWhileWatched(looks: Channel<Unit>): Int = runBlocking {
        looks.send(Unit)
        val _ =
            withTimeoutOrNull(WATCHED_MS) {
                syncAfterEach(looks, SystemAction::pauseAfter) {
                    listOfNotNull(sync(action, isTaken = true, stored, this@putsWhileWatched))
                }
            }
        puts
    }

    @Test
    fun `the change that this app makes itself is not answered`() {
        val looks = Channel<Unit>(Channel.CONFLATED)
        val phone = Phone(isWritable = true) { looks.trySend(Unit) }
        assertEquals(1, phone.putsWhileWatched(looks))
        assertNull(sync(action, isTaken = true, stored, phone))
    }

    @Test
    fun `somebody who takes the delay away each time is not raced`() {
        val looks = Channel<Unit>(Channel.CONFLATED)
        val phone =
            Phone(isWritable = true) {
                delay = "null"
                looks.trySend(Unit)
            }
        assertEquals(1, phone.putsWhileWatched(looks))
    }

    @Test
    fun `an extension hears the buttons only while the user allows it`() {
        val stored = mapOf("shots" to setOf(ShortcutEvent.POWER_VOLUME_DOWN.wire), "other" to setOf("gone"))
        val id = checkNotNull(ExtensionId.parse("shots"))
        assertEquals(mapOf(id to setOf(ShortcutEvent.POWER_VOLUME_DOWN)), listening(stored) { true })
        assertEquals(emptyMap<ExtensionId, Set<ShortcutEvent>>(), listening(stored) { false })
    }

    @Test
    fun `after a stop no buttons are taken, as nobody is left to put the delay back`() {
        val id = checkNotNull(ExtensionId.parse("shots"))
        val active = mapOf(id to setOf(ShortcutEvent.POWER_VOLUME_DOWN))
        assertEquals(
            listOf(StopMark.NONE),
            StopMark.entries.filter { takenEvents(active, it).isNotEmpty() },
        )
    }

    @Test
    fun `nothing is remembered on a phone that refuses`() {
        sync(action, isTaken = true, stored, Phone(isWritable = false))

        assertFalse(action.key in stored)
    }
}
