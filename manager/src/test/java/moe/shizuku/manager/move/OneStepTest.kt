package moe.shizuku.manager.move

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OneStepTest {
    private val scope = CoroutineScope(Dispatchers.IO)

    @After fun stop() = scope.cancel()

    @Test
    fun `whoever hears that a step is over can begin the next at once`() {
        val hasBoth = CountDownLatch(2)
        lateinit var steps: OneStep<Int>
        steps =
            OneStep(scope, lock = this) { ended ->
                hasBoth.countDown()
                if (ended == 1) steps.begin { 2 }
            }
        steps.begin { 1 }
        assertTrue("the second did not begin", hasBoth.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a step that is under way is not begun again`() {
        val begun = AtomicInteger()
        val steps = OneStep<Unit>(scope, lock = this) {}
        val hasBegun = CountDownLatch(1)
        repeat(2) {
            steps.begin {
                begun.incrementAndGet()
                hasBegun.countDown()
                awaitCancellation()
            }
        }
        assertTrue(hasBegun.await(5, TimeUnit.SECONDS))
        assertEquals(1, begun.get())
    }
}
