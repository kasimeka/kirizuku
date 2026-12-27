package moe.shizuku.manager.ext.review

import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewTicksTest {
    private val all = ReviewTicks(listOf("a", "b", "c"))

    @Test
    fun `all of it is sent on when the user changes nothing`() {
        assertEquals(listOf("a", "b", "c"), all.ticked.toList())
    }

    @Test
    fun `what the user unticks is not sent on, until it is ticked again`() {
        val some = all.with("b", isTicked = false)

        assertEquals(setOf("a", "c"), some.ticked)
        assertEquals(setOf("a", "b", "c"), some.with("b", isTicked = true).ticked)
    }

    @Test
    fun `nothing is left when all are unticked`() {
        assertEquals(emptySet<String>(), all.all.fold(all) { ticks, key -> ticks.with(key, false) }.ticked)
    }
}
