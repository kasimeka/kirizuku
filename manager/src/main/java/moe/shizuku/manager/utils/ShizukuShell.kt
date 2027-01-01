package moe.shizuku.manager.utils

import java.io.IOException
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.log.Spooled
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuCallException

/** The shell user, through Shizuku. */
object ShizukuShell : Shell {

    /** Null when the command couldn't run at all (server down or gone meanwhile, permission denied, no output). */
    override fun output(command: String): String? {
        val process = newShellProcess(command) ?: return null

        return try {
            process.inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null }
        } catch (e: IOException) {
            Log.event(ShellEvent(COMMAND_FAILED, error = ErrorClass.of(e)))
            null
        } catch (e: ShizukuCallException) {
            Log.event(ShellEvent(COMMAND_FAILED, error = ErrorClass.of(e)))
            null
        } finally {
            val _ = runCatching { process.destroy() }
        }
    }

    override fun ok(command: String): Boolean {
        val code = exitCode(command)
        if (code != 0) Log.event(ShellEvent(COMMAND_FAILED, exitCode = code))
        return code == 0
    }

    /** Commands like `am force-stop` print nothing either way, so the exit code is the only answer. */
    private fun exitCode(command: String): Int? =
        output("{ $command ; } > /dev/null 2>&1; echo \$?")
            ?.lineSequence()
            ?.lastOrNull { it.isNotBlank() }
            ?.trim()
            ?.toIntOrNull()
}

fun runShellCommand(cmd: String): String? = ShizukuShell.output(cmd)

/**
 * The server's and the starter's records, read through the server since their spools are the shell user's alone, into
 * this app's log; how many were new. Blocking. `tail -c` bounds each read to what its spool may hold.
 */
fun collectSpooledRecords(): Int =
    Spooled.entries.sumOf { spool ->
        Log.collect(spool, runShellCommand("tail -c ${spool.maxBytes} ${spool.path} 2>/dev/null"))
    }

/**
 * Starts [cmd] as shell through Shizuku and hands the process back without waiting for it.
 *
 * [runShellCommand] reads the output to the end, which is what almost every command here wants and is exactly wrong for
 * `logcat`: it never ends. The caller reads the stream itself and kills the process when it has seen enough.
 *
 * Null when there is nothing to start it with - no server, or the call refused - so a caller can say so rather than
 * sitting in front of a stream that will never produce anything.
 */
@Suppress("TooGenericExceptionCaught") // A binder call rethrows whatever the server threw.
fun newShellProcess(cmd: String): Process? {
    if (!Shizuku.pingBinder()) return null

    return try {
        Shizuku.newProcess(listOf("sh", "-c", WithoutRoot.command(cmd)))
    } catch (e: RuntimeException) {
        Log.event(ShellEvent(PROCESS_FAILED, error = ErrorClass.of(e)))
        null
    }
}
