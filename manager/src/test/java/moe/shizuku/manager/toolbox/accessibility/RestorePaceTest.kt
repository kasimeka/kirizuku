package moe.shizuku.manager.toolbox.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RestorePaceTest {
    @Test
    fun `a service that is taken away each time is put back ever more rarely`() {
        var pace = RestorePace.CALM
        var now = 0L
        val gaps =
            List(12) {
                pace = pace.afterRestore(now)
                pace.gapMs(now).also { now += it }
            }
        assertEquals(listOf(3_000L, 6_000L, 12_000L), gaps.take(3))
        assertEquals(gaps.sorted(), gaps)
        assertEquals(RestorePace.GAP_MS_MAX, gaps.last())
    }

    @Test
    fun `after a calm while it is put back at once again`() {
        val fought = (0..5L).fold(RestorePace.CALM) { pace, at -> pace.afterRestore(at) }
        assertTrue(fought.gapMs(5) > RestorePace.GAP_MS_MIN)
        val later = 5 + RestorePace.CALM_AFTER_MS
        assertEquals(RestorePace.GAP_MS_MIN, fought.gapMs(later))
        assertEquals(RestorePace.GAP_MS_MIN, fought.afterRestore(later).gapMs(later))
    }
}
