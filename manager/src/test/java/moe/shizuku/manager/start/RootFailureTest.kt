package moe.shizuku.manager.start

import moe.shizuku.manager.log.StarterFatal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootFailureTest {
    private fun ended(fatal: StarterFatal? = null) = RootRun.Ended(spoke = true, fatal)

    @Test
    fun `a phone whose root is gone is told apart from one that never had it`() {
        assertEquals(RootFailure.NOT_THERE, rootFailure(RootRun.NoSuchProgram, workedBefore = false))
        assertEquals(RootFailure.GONE, rootFailure(RootRun.NoSuchProgram, workedBefore = true))
    }

    @Test
    fun `root that ends without a word of the starter refused`() =
        assertEquals(
            RootFailure.REFUSED,
            rootFailure(RootRun.Ended(spoke = false, fatal = null), workedBefore = true),
        )

    @Test
    fun `only the drop has a failure of its own among the starter's`() {
        assertEquals(RootFailure.CANNOT_DROP, rootFailure(ended(StarterFatal.DROP), workedBefore = true))
        assertEquals(
            setOf(RootFailure.STARTER),
            (StarterFatal.entries - StarterFatal.DROP).map { rootFailure(ended(it), workedBefore = true) }.toSet(),
        )
    }

    @Test fun `a starter that did its work is no failure`() = assertNull(rootFailure(ended(), workedBefore = false))
}
