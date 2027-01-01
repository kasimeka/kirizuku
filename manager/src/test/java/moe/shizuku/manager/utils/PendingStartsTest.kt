package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingStartsTest {
    private val starts = PendingStarts<String>()

    @Test
    fun `a service that runs is ended at once`() {
        assertTrue(starts.mayEnd("watchdog"))
        starts.asked("watchdog")
        assertFalse(starts.ended("watchdog") { error("nobody asked for the end") })
        assertTrue(starts.mayEnd("watchdog"))
    }

    @Test
    fun `an end that comes before the start is through waits for it`() {
        starts.asked("watchdog")
        assertFalse(starts.mayEnd("watchdog"))
        assertTrue(starts.ended("watchdog") { true })
        assertTrue(starts.mayEnd("watchdog"))
    }

    @Test
    fun `a start that was wanted after the end stands`() {
        starts.asked("watchdog")
        val _ = starts.mayEnd("watchdog")
        starts.asked("watchdog")
        assertFalse(starts.ended("watchdog") { error("the last one wants it to run") })
    }

    @Test
    fun `the end waits for the last start that is on its way`() {
        starts.asked("watchdog")
        starts.asked("watchdog")
        val _ = starts.mayEnd("watchdog")
        assertEquals(listOf(false, true), listOf(false, true).map { isLast -> starts.ended("watchdog") { isLast } })
    }

    @Test
    fun `a start that Android refused holds no end back`() {
        starts.asked("watchdog")
        starts.gaveUp("watchdog")
        assertTrue(starts.mayEnd("watchdog"))
    }
}
