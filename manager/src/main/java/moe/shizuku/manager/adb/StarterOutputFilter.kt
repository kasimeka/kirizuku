package moe.shizuku.manager.adb

import moe.shizuku.manager.log.ServerWatch
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StarterFatal

/**
 * What one line of the native starter's output says it found and did. The starter prints these lines as a protocol:
 * this is the one place that reads them, and the start record carries what they said. Progress chatter says nothing.
 */
internal sealed interface StarterLine {
    data class FoundServer(val pid: Int) : StarterLine

    data class KilledServer(val pid: Int) : StarterLine

    data class CannotKill(val pid: Int) : StarterLine

    data class ServerPid(val pid: Int) : StarterLine

    data class Signalled(val signal: Int, val afterMs: Int) : StarterLine

    data class Exited(val code: Int, val afterMs: Int) : StarterLine

    data class Running(val afterMs: Int) : StarterLine

    data class Fatal(val kind: StarterFatal) : StarterLine

    data object NoLogPlace : StarterLine

    data object LogPlace : StarterLine

    data object Warning : StarterLine
}

/** The lines that carry numbers, tried in order, each with what its numbers make. */
private val NUMBERED: List<Pair<Regex, (List<Int>) -> StarterLine>> =
    listOf(
        Regex("""found active server process (\d+)""") to { n -> StarterLine.FoundServer(n[0]) },
        Regex("""(?:can't kill|failed to kill) (\d+)""") to { n -> StarterLine.CannotKill(n[0]) },
        Regex("""killed process (\d+)""") to { n -> StarterLine.KilledServer(n[0]) },
        Regex("""shizuku_server pid is (\d+)""") to { n -> StarterLine.ServerPid(n[0]) },
        Regex("""killed by signal (\d+), (\d+) ms""") to { n -> StarterLine.Signalled(n[0], n[1]) },
        Regex("""exited with (\d+), (\d+) ms""") to { n -> StarterLine.Exited(n[0], n[1]) },
        Regex("""still running (\d+) ms""") to { n -> StarterLine.Running(n[0]) },
    )

/** The fatal lines' wording, each to the exit it leads to. */
private val FATALS =
    listOf(
        "run Shizuku from the adb shell user" to StarterFatal.WRONG_UID,
        "can't create pipe" to StarterFatal.PIPE,
        "can't fork" to StarterFatal.FORK,
        "can't start the server" to StarterFatal.APP_PROCESS,
        "path of manager" to StarterFatal.APK_PATH,
        "can't access manager" to StarterFatal.APK_PATH,
    )

internal fun parseStarterLine(line: String): StarterLine? {
    val text = line.trim()
    if (text.startsWith("fatal:")) {
        return StarterLine.Fatal(FATALS.firstOrNull { text.contains(it.first) }?.second ?: StarterFatal.OTHER)
    }
    val numbered = NUMBERED.firstNotNullOfOrNull { (regex, make) ->
        val numbers = regex.find(text)?.groupValues?.drop(1)?.map { it.toIntOrNull() }
        numbers?.takeIf { all -> all.none { it == null } }?.map { it ?: 0 }?.let(make)
    }
    return when {
        numbered != null -> numbered
        text.contains("no writable place for the starter's log") -> StarterLine.NoLogPlace
        text.contains("starter log is ") -> StarterLine.LogPlace
        text.startsWith("warn:") -> StarterLine.Warning
        else -> null
    }
}

/** Adds what a starter line said to the start it belongs to. */
internal fun Start.note(line: StarterLine) {
    when (line) {
        is StarterLine.FoundServer -> oldServersFound++
        is StarterLine.KilledServer -> oldServersKilled++
        is StarterLine.CannotKill -> oldServersUnkillable++
        is StarterLine.ServerPid -> serverPid = line.pid
        is StarterLine.Signalled -> {
            serverWatch = ServerWatch.SIGNALLED
            serverSignal = line.signal
            watchedMs = line.afterMs
        }
        is StarterLine.Exited -> {
            serverWatch = ServerWatch.EXITED
            serverExitCode = line.code
            watchedMs = line.afterMs
        }
        is StarterLine.Running -> {
            serverWatch = ServerWatch.RUNNING
            watchedMs = line.afterMs
        }
        is StarterLine.Fatal -> starterFatal = line.kind
        StarterLine.NoLogPlace -> starterLogWritable = false
        StarterLine.LogPlace -> starterLogWritable = true
        StarterLine.Warning -> starterWarnings++
    }
}

/**
 * The starter's output arrives in whatever pieces the connection delivers, not in lines, so a line can be split across
 * two chunks. Collects them and hands over only the complete lines that say something.
 */
internal class StarterLineBuffer(private val onLine: (StarterLine) -> Unit) {
    private val pending = StringBuilder()

    fun append(chunk: String) {
        pending.append(chunk)
        while (true) {
            val newline = pending.indexOf("\n")
            if (newline < 0) return
            val line = pending.substring(0, newline)
            pending.delete(0, newline + 1)
            parseStarterLine(line)?.let(onLine)
        }
    }

    /** The last line has no newline after it when the command ends, so it is read here. */
    fun flush() {
        val line = pending.toString()
        pending.setLength(0)
        parseStarterLine(line)?.let(onLine)
    }
}
