package moe.shizuku.manager.adb

import moe.shizuku.manager.log.ServerWatch
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartMethod
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.log.StarterFatal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StarterOutputFilterTest {

    @Test
    fun `the lines that say what the starter did are read into what they said`() {
        assertEquals(StarterLine.FoundServer(1234), parseStarterLine("info: found active server process 1234"))
        assertEquals(StarterLine.KilledServer(1234), parseStarterLine("info: killed process 1234"))
        assertEquals(StarterLine.ServerPid(99), parseStarterLine("info: shizuku_server pid is 99"))
        assertEquals(
            StarterLine.Signalled(9, 120),
            parseStarterLine("warn: the server was killed by signal 9, 120 ms after it started"),
        )
        assertEquals(
            StarterLine.Exited(1, 40),
            parseStarterLine("warn: the server exited with 1, 40 ms after it started"),
        )
        assertEquals(
            StarterLine.Running(3000),
            parseStarterLine("info: the server is still running 3000 ms after it was started"),
        )
        assertEquals(StarterLine.Fatal(StarterFatal.FORK), parseStarterLine("fatal: can't fork"))
        assertEquals(
            StarterLine.Fatal(StarterFatal.WRONG_UID),
            parseStarterLine("fatal: run Shizuku from the adb shell user (uid=10234)."),
        )
        assertEquals(
            StarterLine.CannotKill(77),
            parseStarterLine("warn: can't kill 77 (owned by another uid), starting anyway"),
        )
        assertEquals(StarterLine.Warning, parseStarterLine("warn: can't switch cgroup: every path refused"))
        assertEquals(
            StarterLine.NoLogPlace,
            parseStarterLine(
                "warn: no writable place for the starter's log in /storage/emulated/0/Android/data/x/files"
            ),
        )
    }

    @Test
    fun `progress chatter and blank lines say nothing`() {
        assertNull(parseStarterLine("info: checking for existing server processes..."))
        assertNull(parseStarterLine("info: use apk path from argv"))
        assertNull(parseStarterLine("   "))
    }

    @Test
    fun `a starter's lines fill in its start's record`() {
        val start = Start(StartMethod.WIRELESS, StartTrigger.HOME_START)
        listOf(
                "info: found active server process 10",
                "info: killed process 10",
                "info: shizuku_server pid is 11",
                "warn: the server exited with 1, 40 ms after it started",
            )
            .mapNotNull(::parseStarterLine)
            .forEach(start::note)
        assertEquals(1, start.oldServersFound)
        assertEquals(1, start.oldServersKilled)
        assertEquals(11, start.serverPid)
        assertEquals(ServerWatch.EXITED, start.serverWatch)
        assertEquals(1, start.serverExitCode)
        assertEquals(40, start.watchedMs)
    }

    @Test
    fun `a line split across chunks is passed on whole, once`() {
        val seen = mutableListOf<StarterLine>()
        val buffer = StarterLineBuffer { seen += it }

        buffer.append("info: checking\nwarn: the server was ki")
        assertEquals(emptyList<StarterLine>(), seen)
        buffer.append("lled by signal 9, 5 ms\ninfo: killed pro")
        assertEquals(listOf<StarterLine>(StarterLine.Signalled(9, 5)), seen)
        buffer.append("cess 5")
        buffer.flush()
        assertEquals(listOf(StarterLine.Signalled(9, 5), StarterLine.KilledServer(5)), seen)
    }
}
