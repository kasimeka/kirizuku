package moe.shizuku.manager.start

import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatedWriteTest {
    private var passes = 0
    private var rootStarts = 0

    private fun write(times: Int, direct: () -> Boolean, server: suspend () -> Boolean): Boolean = runBlocking {
        writeOverAndOver(
            pauseMs = 1,
            isWanted = { passes < times },
            pass = {
                passes++
                direct()
            },
            shells =
                listOf(
                    server,
                    {
                        rootStarts++
                        passes += WRITES_OF_ROOT
                        true
                    },
                ),
        )
    }

    @Test
    fun `root is started once for all the writes that Android refuses the app`() {
        assertTrue(write(times = 80, direct = { false }, server = { false }))
        assertEquals("the app goes on after root has ended", 80, passes)
        assertEquals(1, rootStarts)
    }

    @Test
    fun `a write refused after some that took goes to root as well`() {
        assertTrue(write(times = 80, direct = { passes < 5 }, server = { false }))
        assertEquals(1, rootStarts)
    }

    @Test
    fun `one refused write without another way does not end the app's own`() {
        val isTaken = runBlocking {
            writeOverAndOver(pauseMs = 1, { passes < 10 }, pass = { ++passes != 5 }, shells = listOf({ false }))
        }
        assertTrue(isTaken)
        assertEquals(10, passes)
    }

    @Test
    fun `root is left alone while the app writes, and while the server does`() {
        assertTrue(write(times = 10, direct = { true }, server = { error("not asked") }))
        assertEquals(10, passes)
        passes = 0
        assertTrue(
            write(
                times = 10,
                direct = { false },
                server = {
                    passes = 10
                    true
                },
            )
        )
        assertEquals(0, rootStarts)
    }

    private fun shell(script: String): Process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()

    private fun follow(script: String, isWanted: (Int) -> Boolean): Pair<Followed, Int> = runBlocking {
        var written = 0
        val process = shell(script)
        val followed = withTimeout(WAIT_MS_MAX) { process.follow({ isWanted(written) }) { written++ } }
        assertTrue("the program ended", process.waitFor(WAIT_MS_MAX, TimeUnit.MILLISECONDS))
        followed to written
    }

    @Test
    fun `one shell writes as often as it is told, and says so each time`() {
        val (followed, written) = follow("echo root; " + repeatedCommand("true", times = 5, pauseMs = 1)) { true }
        assertEquals(Followed(saidRoot = true, took = true, ended = true), followed)
        assertEquals(5, written)
    }

    @Test
    fun `a refusal ends the shell's loop`() {
        val (followed, written) = follow(repeatedCommand("false", times = 1_000_000, pauseMs = 1)) { true }
        assertFalse(followed.took)
        assertEquals(0, written)
    }

    @Test
    fun `the shell is ended when no more writes are wanted`() {
        val (followed, written) = follow(repeatedCommand("true", times = 1_000_000, pauseMs = 1)) { it < 3 }
        assertEquals(Followed(saidRoot = false, took = true, ended = false), followed)
        assertTrue(written >= 3)
    }

    @Test
    fun `root that never answered is not asked again, and one that was stopped early is`() {
        val silent = Followed(saidRoot = false, took = false, ended = false)
        assertTrue(silent.lostRoot(waited = 10.seconds))
        assertFalse(silent.lostRoot(waited = 1.seconds))
        assertTrue(silent.copy(ended = true).lostRoot(waited = 1.seconds))
        assertFalse(silent.copy(saidRoot = true).lostRoot(waited = 60.seconds))
    }

    /** As with root, which an app cannot end: only the other end of its output is closed. */
    @Test
    fun `the loop ends by itself when nobody listens any more`() {
        val process = shell(repeatedCommand("true", times = 1_000_000, pauseMs = 1))
        try {
            assertEquals('o'.code, process.inputStream.read())
            process.inputStream.close()
            assertTrue(process.waitFor(WAIT_MS_MAX, TimeUnit.MILLISECONDS))
        } finally {
            process.destroy()
        }
    }

    private companion object {
        const val WRITES_OF_ROOT = 10
        const val WAIT_MS_MAX = 30_000L
    }
}
