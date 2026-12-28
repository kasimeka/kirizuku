package moe.shizuku.manager.ext.server

import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ServerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeardEventsTest {
    private val stored = FakePreferences()
    private val id = requireNotNull(ExtensionId.parse("firewall"))
    private val started = Heard(ServerEvent.STARTED, "7:100")
    private val stopped = Heard(ServerEvent.STOPPED, null)

    private fun process() = HeardEvents { stored }

    @Test
    fun `an event whose hook did not come to its end is told again by the next process`() {
        process().waits(id, started)
        assertNull(process().last(id))
    }

    @Test
    fun `an event that still waits is not told twice`() {
        val events = process()
        events.waits(id, started)
        assertEquals(started, events.last(id))
        events.told(id, started)
        assertEquals(started, events.last(id))
        assertEquals(started, process().last(id))
    }

    @Test
    fun `an event that was dropped was not heard`() {
        val events = process()
        events.waits(id, started)
        events.waits(id, stopped)
        events.dropped(id, started)
        assertNull(process().last(id))
        assertEquals(stopped, events.last(id))
    }

    @Test
    fun `a hook that ends after its extension was turned off leaves nothing behind`() {
        val events = process()
        events.waits(id, started)
        events.forget(id)
        events.told(id, started)
        assertNull(events.last(id))
    }
}
