package moe.shizuku.manager.stop

import org.junit.Assert.assertEquals
import org.junit.Test

class StopMarkTest {
    private fun running(mark: StopMark) = BackgroundPart.entries.filter { it.mayRun(mark) }

    @Test
    fun `everything may run until it is stopped`() {
        assertEquals(BackgroundPart.entries.toList(), running(StopMark.NONE))
    }

    @Test
    fun `what needs no server outlives a stop`() {
        assertEquals(
            listOf(BackgroundPart.ACCESSIBILITY_LOCK, BackgroundPart.SOUND_LOCK, BackgroundPart.UPDATE_CHECK),
            running(StopMark.STOP),
        )
        assertEquals(running(StopMark.STOP), running(StopMark.STOP_UNTIL_START))
    }

    @Test
    fun `nothing outlives harakiri`() {
        assertEquals(emptyList<BackgroundPart>(), running(StopMark.HARAKIRI))
    }

    @Test
    fun `a stop in the kirizuku of another user holds here too, and ends no more than Shizuku`() {
        val here = listOf(StopMark.NONE, StopMark.STOP, StopMark.HARAKIRI)
        assertEquals(
            listOf(StopMark.STOP, StopMark.STOP, StopMark.HARAKIRI),
            here.map { it.stoppedElsewhere(isUntilStart = false) },
        )
        assertEquals(
            listOf(StopMark.STOP_UNTIL_START, StopMark.STOP_UNTIL_START, StopMark.HARAKIRI),
            here.map { it.stoppedElsewhere(isUntilStart = true) },
        )
    }

    @Test
    fun `a restart of the phone ends a stop only, and only with start on boot`() {
        val afterBoot =
            StopMark.entries.flatMap { mark ->
                listOf(true, false).map { startsOnBoot -> Triple(mark, startsOnBoot, mark.afterBoot(startsOnBoot)) }
            }
        assertEquals(
            listOf(
                Triple(StopMark.NONE, true, StopMark.NONE),
                Triple(StopMark.NONE, false, StopMark.NONE),
                Triple(StopMark.STOP, true, StopMark.NONE),
                Triple(StopMark.STOP, false, StopMark.STOP),
                Triple(StopMark.STOP_UNTIL_START, true, StopMark.STOP_UNTIL_START),
                Triple(StopMark.STOP_UNTIL_START, false, StopMark.STOP_UNTIL_START),
                Triple(StopMark.HARAKIRI, true, StopMark.HARAKIRI),
                Triple(StopMark.HARAKIRI, false, StopMark.HARAKIRI),
            ),
            afterBoot,
        )
    }

    @Test
    fun `a stop that did not happen takes back its own mark only`() {
        val set = StopMark.STOP
        assertEquals(
            listOf(StopMark.NONE, StopMark.NONE, StopMark.STOP_UNTIL_START, StopMark.HARAKIRI),
            StopMark.entries.map { it.takenBack(set, before = StopMark.NONE) },
        )
    }

    @Test
    fun `each mark is read back as it was stored`() {
        assertEquals(
            StopMark.entries.toList(),
            StopMark.entries.map { StopMark.fromStored(it.stored, wasStopped = false) },
        )
    }

    @Test
    fun `a stop from before the marks is a stop`() {
        assertEquals(StopMark.STOP, StopMark.fromStored(null, wasStopped = true))
        assertEquals(StopMark.NONE, StopMark.fromStored(null, wasStopped = false))
    }
}
