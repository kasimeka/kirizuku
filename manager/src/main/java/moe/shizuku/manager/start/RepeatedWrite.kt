package moe.shizuku.manager.start

import java.io.IOException
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.newShellProcess
import rikka.shizuku.ShizukuCallException

private const val MS_PER_SECOND = 1000.0

/**
 * Writes with [pass], every [pauseMs] for as long as it [isWanted]. The first that Android refuses goes to [shells],
 * each of which writes over and over by itself: starting a program for every write would lose the pace. They are asked
 * once. Whether any write took.
 */
internal suspend fun writeOverAndOver(
    pauseMs: Long,
    isWanted: () -> Boolean,
    pass: () -> Boolean,
    shells: List<suspend () -> Boolean>,
): Boolean {
    var took = false
    var shellsAreLeft = true
    while (true) {
        val byApp = pass()
        took = took || byApp
        if (!byApp && shellsAreLeft) {
            shellsAreLeft = false
            took = shells.count { isWanted() && it() } > 0 || took
        }
        if (!took || !isWanted()) return took
        delay(pauseMs)
    }
}

/**
 * [command] over and over, with "ok" after each time it worked. It ends with the first refusal, and when nobody listens
 * any more: an app cannot end what runs as root.
 */
internal fun repeatedCommand(command: String, times: Int, pauseMs: Long): String {
    val pause = String.format(Locale.ROOT, "%.3f", pauseMs / MS_PER_SECOND)
    return "i=0; while [ \$i -lt $times ]; do $command && echo ok || exit 1; sleep $pause; i=\$((i+1)); done"
}

/** Runs [repeated] through the server for as long as it [isWanted]; whether a write took. */
internal suspend fun repeatThroughServer(repeated: String, isWanted: () -> Boolean, onWritten: () -> Unit): Boolean =
    newShellProcess(repeated)?.follow(isWanted, onWritten)?.took == true

/** As [repeatThroughServer], in one process of root, by the rules of [runAsRoot]. */
internal suspend fun repeatAsRoot(repeated: String, isWanted: () -> Boolean, onWritten: () -> Unit): Boolean {
    if (!ShizukuSettings.getRootWorked()) return false
    val process =
        try {
            ProcessBuilder("su", "-c", "echo root; $repeated").redirectErrorStream(true).start()
        } catch (_: IOException) {
            return false
        }
    val begun = TimeSource.Monotonic.markNow()
    val followed = process.follow(isWanted, onWritten)
    if (followed.lostRoot(begun.elapsedNow())) ShizukuSettings.setRootWorked(false)
    return followed.took
}

/** [ended] is whether the program ended by itself. */
internal data class Followed(val saidRoot: Boolean, val took: Boolean, val ended: Boolean)

/** Without an answer after [waited] its question is most likely on the screen, and would come up again each time. */
internal fun Followed.lostRoot(waited: Duration): Boolean =
    !saidRoot && (ended || waited.inWholeMilliseconds >= ROOT_COMMAND_MS_MAX)

/** Reads what this prints until it ends or is not [isWanted] any more, and ends it then. */
internal suspend fun Process.follow(isWanted: () -> Boolean, onWritten: () -> Unit): Followed = coroutineScope {
    val reading =
        async(Dispatchers.IO) {
            var saidRoot = false
            var took = false
            try {
                inputStream.bufferedReader().forEachLine { line ->
                    if (line == "root") saidRoot = true
                    if (line == "ok") {
                        took = true
                        onWritten()
                    }
                }
            } catch (_: IOException) {
                // The program was ended below.
            } catch (_: ShizukuCallException) {
                // The server is gone.
            }
            saidRoot to took
        }
    val ended =
        try {
            while (reading.isActive && isWanted()) delay(FOLLOW_POLL_MS)
            !reading.isActive
        } finally {
            // Ends the read above, which no cancellation interrupts.
            val _ = runCatching { destroy() }
        }
    val (saidRoot, took) = reading.await()
    Followed(saidRoot, took, ended)
}

private const val FOLLOW_POLL_MS = 20L
