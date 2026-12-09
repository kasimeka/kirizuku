package moe.shizuku.manager.utils

import java.io.IOException
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.log.ShellWhat
import rikka.shizuku.Shizuku

/**
 * Runs [cmd] as shell through Shizuku and returns its output, or null when it couldn't run at all (server down,
 * permission denied, no output).
 *
 * For the few facts an app is not allowed to read itself the SELinux status lives in selinuxfs, which is world-readable
 * on disk but denied to app domains by policy.
 */
fun runShellCommand(cmd: String): String? {
    val process = newShellProcess(cmd) ?: return null

    return try {
        process.inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null }
    } catch (e: IOException) {
        Log.event(ShellEvent(ShellWhat.COMMAND_FAILED, error = ErrorClass.of(e)))
        null
    } finally {
        runCatching { process.destroy() }
    }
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
        Shizuku.newProcess(listOf("sh", "-c", cmd))
    } catch (e: RuntimeException) {
        Log.event(ShellEvent(ShellWhat.PROCESS_FAILED, error = ErrorClass.of(e)))
        null
    }
}
