package moe.shizuku.manager.ext.cap

import org.junit.Assert.assertEquals
import org.junit.Test

class NewestOnlyTest {
    @Test
    fun `however many are given, the busy thread gets one, the newest`() {
        val posted = ArrayDeque<() -> Unit>()
        val shown = mutableListOf<Int>()
        val newest = NewestOnly(post = posted::addLast, show = shown::add)
        repeat(1_000) { newest.give(it) }
        assertEquals(1, posted.size)
        posted.removeFirst()()
        newest.give(1_000)
        posted.removeFirst()()
        assertEquals(listOf(999, 1_000), shown)
    }
}
