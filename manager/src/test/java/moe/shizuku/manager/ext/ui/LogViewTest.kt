package moe.shizuku.manager.ext.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LogViewTest {
    @Test
    fun `every match in a line is found, whatever its case`() {
        assertEquals(listOf(0..3, 9..12), matchesOf("Boom and boom", "BOOM"))
    }

    @Test
    fun `matches do not overlap, and nothing looked for is nowhere`() {
        assertEquals(listOf(0..1, 2..3), matchesOf("aaaaa", "aa"))
        assertEquals(emptyList<IntRange>(), matchesOf("boom", ""))
        assertEquals(emptyList<IntRange>(), matchesOf("boom", null))
    }
}
