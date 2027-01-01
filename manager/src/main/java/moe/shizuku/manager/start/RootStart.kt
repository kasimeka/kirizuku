package moe.shizuku.manager.start

import androidx.annotation.StringRes
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.StarterLineBuffer
import moe.shizuku.manager.adb.note
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartFailure
import moe.shizuku.manager.log.StarterFatal
import moe.shizuku.manager.manage.PowerControl
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.shizuku.server.RevokedRoot

/** Why root did not start Shizuku, each with what the user can do about it. */
internal enum class RootFailure(val logged: StartFailure, @param:StringRes val message: Int) {
    /** No program gives root, or it hides from an app it was told to refuse, which looks the same. */
    NOT_THERE(StartFailure.ROOT_NOT_THERE, R.string.start_failed_root_not_there),

    /** As above, after root has worked: a system update takes it away. */
    GONE(StartFailure.ROOT_GONE, R.string.start_failed_root_gone),
    REFUSED(StartFailure.ROOT_REFUSED, R.string.start_failed_root_refused),
    UNANSWERED(StartFailure.ROOT_UNANSWERED, R.string.start_failed_root_unanswered),
    CANNOT_DROP(StartFailure.ROOT_CANNOT_DROP, R.string.start_failed_root_cannot_drop),
    STARTER(StartFailure.ROOT_STARTER, R.string.start_failed_root_starter),
}

internal class RootStartException(val failure: RootFailure, cause: Throwable? = null) :
    Exception(failure.name.lowercase(), cause)

/** A server that runs as root was asked to leave for one over ADB, and did not. */
internal class RootServerStaysException : Exception("the server that runs as root did not leave")

/** How the program that gives root ended. */
internal sealed interface RootRun {
    data object NoSuchProgram : RootRun

    data object Unanswered : RootRun

    /** [spoke] is whether the starter said anything, so ran at all; [serverEnded], whether it saw its server end. */
    data class Ended(val spoke: Boolean, val fatal: StarterFatal?, val serverEnded: Boolean) : RootRun
}

/** What went wrong, or null when a server is on its way. */
internal fun rootFailure(run: RootRun, workedBefore: Boolean): RootFailure? =
    when (run) {
        NoSuchProgram -> if (workedBefore) GONE else NOT_THERE
        Unanswered -> UNANSWERED
        is Ended ->
            when {
                !run.spoke -> REFUSED
                run.fatal == DROP -> CANNOT_DROP
                run.fatal != null || run.serverEnded -> STARTER
                else -> null
            }
    }

/** What `su` runs: [starter], after it left who lost root since a server that runs as root was there. */
internal fun rootStart(starter: String, drop: Boolean, lostRoot: Set<Int>, userId: Int): String =
    // Nothing of it may look like a word of the starter.
    "{ ${RevokedRoot.leave(lostRoot, userId)}; } 2>/dev/null; $starter" + if (drop) " --drop" else ""

internal object RootStarter {
    /** Root managers ask for a minute at most, and count down on their own. */
    private const val ANSWER_MS_MAX = 90_000L

    /**
     * Runs the starter as root. Only a start with Root comes here: root managers put a question on the screen for it.
     */
    suspend fun start(record: Start) {
        // The server that comes could not.
        if (ShizukuSettings.getRootDrop()) PowerControl.restoreUnderRoot()
        val command =
            rootStart(
                Starter.internalCommand,
                ShizukuSettings.getRootDrop(),
                RootGrants.takenUntold(),
                UserHandleCompat.myUserId(),
            )
        val run = run(command, record)
        val failure = rootFailure(run, workedBefore = ShizukuSettings.getRootWorked())
        if (failure == REFUSED) ShizukuSettings.setRootWorked(false)
        if (failure != null) throw RootStartException(failure)
        ShizukuSettings.setRootWorked(true)
    }

    private suspend fun run(command: String, record: Start): RootRun = coroutineScope {
        val process =
            try {
                ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            } catch (_: IOException) {
                return@coroutineScope RootRun.NoSuchProgram
            }
        val reading =
            async(Dispatchers.IO) {
                val spoke = process.inputStream.readStarter(record)
                record.suExitCode = process.waitFor()
                val serverEnded = record.serverWatch == EXITED || record.serverWatch == SIGNALLED
                RootRun.Ended(spoke, record.starterFatal, serverEnded)
            }
        try {
            withTimeout(ANSWER_MS_MAX) { reading.await() }
        } catch (_: TimeoutCancellationException) {
            RootRun.Unanswered
        } finally {
            // Ends the read above, which no cancellation interrupts.
            process.destroy()
        }
    }

    /** Whether the starter said anything. */
    private fun InputStream.readStarter(record: Start): Boolean {
        var spoke = false
        val lines = StarterLineBuffer {
            spoke = true
            record.note(it)
        }
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                lines.append(String(buffer, 0, count))
            }
        } catch (_: IOException) {
            // The program was ended above.
        }
        lines.flush()
        return spoke
    }

    private const val BUFFER_BYTES = 4096
}

internal const val ROOT_COMMAND_MS_MAX = 10_000L

/** A line of its own, as some programs that give root warn about something first. */
internal fun String.saysRoot(): Boolean = lines().any { it == "root" }

/** What it printed until it ended, or until [limitMs] were over. */
internal fun Process.saidWithin(limitMs: Long): String = inputStream.use { output ->
    val hasEnded = waitFor(limitMs, TimeUnit.MILLISECONDS)
    // The rest of one that still runs could take any time.
    val bytes = if (hasEnded) output.readBytes() else ByteArray(output.available()).also { output.read(it) }
    String(bytes).trim()
}

/**
 * Runs [command] as root and tells whether it did its work. Blocking. Only for a user whose start with Root succeeded,
 * so that no root manager asks out of nowhere; one that refuses or does not answer is not asked again.
 */
internal fun runAsRoot(command: String): Boolean {
    val process =
        try {
            ProcessBuilder("su", "-c", "echo root; $command && echo ok").redirectErrorStream(true).start()
        } catch (_: IOException) {
            return false
        }
    try {
        val said = process.saidWithin(ROOT_COMMAND_MS_MAX)
        // One that says nothing most likely has its question on the screen, which would come up again each time.
        if (!said.saysRoot()) ShizukuSettings.setRootWorked(false)
        return said.saysOk()
    } catch (_: IOException) {
        return false
    } finally {
        process.destroy()
    }
}
