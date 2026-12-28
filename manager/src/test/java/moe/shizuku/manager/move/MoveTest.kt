package moe.shizuku.manager.move

import kotlinx.serialization.json.Json
import moe.shizuku.manager.move.MoveEvent.Accepted
import moe.shizuku.manager.move.MoveEvent.ApkGone
import moe.shizuku.manager.move.MoveEvent.AppGone
import moe.shizuku.manager.move.MoveEvent.Downloaded
import moe.shizuku.manager.move.MoveEvent.Installed
import moe.shizuku.manager.move.MoveEvent.RemovalStarted
import moe.shizuku.manager.move.MoveEvent.Restored
import moe.shizuku.manager.move.MoveEvent.SetUp
import moe.shizuku.manager.move.MoveEvent.Stopped
import moe.shizuku.manager.move.MoveEvent.TriedAgain
import moe.shizuku.manager.move.MoveStage.Doing
import moe.shizuku.manager.move.MoveStage.Failed
import moe.shizuku.manager.storage.Refusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveTest {
    private val app = NewApp("com.example.kirizuku", "4.0.0", "k.apk", "ab", "https://example.com/k.apk", 5)
    private val problem = MoveProblem.NotDownloaded
    private val events =
        listOf(
            Accepted,
            Downloaded,
            ApkGone,
            Installed,
            AppGone,
            Restored(emptySet()),
            Restored(setOf("settings")),
            SetUp,
            RemovalStarted,
            Stopped(problem),
            TriedAgain,
        )

    /** Every stage that some order of events leads to, each with the ways into it. */
    private val reached: Map<MoveStage, Set<Pair<MoveStage, MoveEvent>>> = buildMap {
        val left = ArrayDeque<MoveStage>(listOf(Doing(OFFERED)))
        val seen = mutableSetOf<MoveStage>()
        while (left.isNotEmpty()) {
            val stage = left.removeFirst()
            if (!seen.add(stage)) continue
            events.forEach { event ->
                stage.after(event)?.let { next ->
                    put(next, get(next).orEmpty() + (stage to event))
                    left += next
                }
            }
        }
    }

    @Test
    fun `the steps follow one another`() {
        val steps =
            listOf(Accepted, Downloaded, Installed, Restored(emptySet()), SetUp, RemovalStarted).runningFold(
                Doing(OFFERED) as MoveStage
            ) { stage, event ->
                stage.after(event)!!
            }

        assertEquals(MoveStep.entries.map(::Doing), steps)
    }

    @Test
    fun `this app is only removed after the new one restored everything`() {
        assertEquals(setOf(Doing(CONFIRMED) to RemovalStarted), reached[Doing(REMOVING)])
        assertEquals(setOf(Doing(SETTING_UP) to SetUp), reached[Doing(CONFIRMED)])
        val intoSetup = reached.getValue(Doing(SETTING_UP)).filter { (from, _) -> from.step != SETTING_UP }
        assertEquals(listOf(Doing(HANDING_OVER) to Restored(emptySet())), intoSetup)
    }

    @Test
    fun `an item that the new app could not restore stops the move and is named`() {
        assertEquals(
            Failed(HANDING_OVER, MoveProblem.Missing(setOf("adb_key"))),
            Doing(HANDING_OVER).after(Restored(setOf("adb_key"))),
        )
    }

    @Test
    fun `a failure is tried again from its own step`() {
        val failed = reached.keys.filterIsInstance<Failed>()

        assertEquals(
            setOf(MoveStep.DOWNLOADING, MoveStep.INSTALLING, MoveStep.HANDING_OVER, MoveStep.SETTING_UP),
            failed.map { it.step }.toSet(),
        )
        failed.forEach { assertEquals(Doing(it.step), it.after(TriedAgain)) }
    }

    @Test
    fun `a late answer changes nothing`() {
        assertNull(Doing(REMOVING).after(Restored(setOf("settings"))))
        assertNull(Failed(DOWNLOADING, problem).after(Downloaded))
        assertNull(Doing(CONFIRMED).after(Stopped(problem)))
    }

    @Test
    fun `an APK that Android cleared away is downloaded again`() {
        assertEquals(Doing(DOWNLOADING), Doing(INSTALLING).after(ApkGone))
    }

    @Test
    fun `a new app that was uninstalled meanwhile is installed and handed everything again`() {
        val afterInstall = MoveStep.entries.filter { it > INSTALLING }
        afterInstall.forEach { assertEquals("$it", Doing(INSTALLING), Doing(it).after(AppGone)) }
        (MoveStep.entries - afterInstall.toSet()).forEach { assertNull("$it", Doing(it).after(AppGone)) }
        assertNull(Failed(HANDING_OVER, problem).after(AppGone))
    }

    @Test
    fun `every stage survives a restart`() {
        val problems = listOf(MoveProblem.NotInstalled("INSTALL_FAILED"), MoveProblem.Refused(Refusal.DAMAGED))
        val stages = reached.keys + problems.map { Failed(HANDING_OVER, it) }

        stages.map { Move(app, it) }.forEach { assertEquals(it, Json.decodeFromString<Move>(Json.encodeToString(it))) }
        assertTrue(stages.size > MoveStep.entries.size)
    }

    @Test
    fun `a newer release is offered until one is installed`() {
        val newer = app.copy(versionName = "4.0.1")

        assertEquals(Move(newer), moveFor(null, newer))
        assertEquals(Move(newer), moveFor(Move(app, Failed(INSTALLING, problem)), newer))
        val halfway = Move(app, Failed(HANDING_OVER, MoveProblem.NoAnswer))
        assertEquals(halfway, moveFor(halfway, newer))
        val same = Move(app, Doing(DOWNLOADING))
        assertEquals(same, moveFor(same, app))
    }
}
