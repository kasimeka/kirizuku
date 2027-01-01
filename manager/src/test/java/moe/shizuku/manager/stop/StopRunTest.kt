package moe.shizuku.manager.stop

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.sourceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** A stop that was confirmed on a screen, and the screen drawn anew before it is through. */
class StopRunTest {
    private val stuck = StopOutcome.HidingStuck(setOf(Signal.VPN))
    private val isThrough = CountDownLatch(1)
    private val stopped = mutableListOf<StopMark>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @get:Rule val limit: Timeout = Timeout.seconds(10)

    private val run =
        StopRun(scope) { mark ->
            isThrough.await()
            stopped += mark
            stuck
        }

    private fun finish() = runBlocking {
        isThrough.countDown()
        scope.coroutineContext.job.children.forEach { it.join() }
    }

    @Test
    fun `the answer waits for the screen that asks next`() {
        run.ask(StopMark.STOP)
        assertEquals(StopProgress.Asking, run.progress)
        run.begin(StopMark.STOP)
        assertEquals(StopProgress.UnderWay, run.progress)
        finish()
        assertEquals(StopMark.STOP to StopProgress.Through(stuck), run.question to run.progress)
        run.close()
        assertEquals(null to StopProgress.Asking, run.question to run.progress)
    }

    @Test
    fun `a stop under way is not begun again`() {
        repeat(2) { run.begin(StopMark.STOP) }
        finish()
        assertEquals(listOf(StopMark.STOP), stopped)
    }

    @Test
    fun `the question leaves no stop to the screen`() {
        val question = sourceOf("StopQuestion", "StopQuestion")
        assertFalse(question, "rememberCoroutineScope" in question)
    }

    @Test
    fun `a stop that fails can be asked for again`() {
        val failures = mutableListOf<Throwable>()
        val catching = CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> failures += e })
        val failing = StopRun(catching) { error("no") }
        failing.begin(StopMark.STOP)
        runBlocking { catching.coroutineContext[Job]?.children?.forEach { it.join() } }
        assertEquals(listOf("no") to StopProgress.Asking, failures.map { it.message } to failing.progress)
    }
}
