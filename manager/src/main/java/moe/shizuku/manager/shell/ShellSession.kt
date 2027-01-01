package moe.shizuku.manager.shell

import android.annotation.SuppressLint
import java.io.BufferedReader
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.ShellEvent
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

data class ShellLine(val text: String, val kind: Kind) {
    /** A list key outside equality, which stays about text and kind. */
    val id: Long = nextId.getAndIncrement()

    enum class Kind {
        COMMAND,
        OUTPUT,
        ERROR,
        INFO,
        EXIT,
    }

    private companion object {
        val nextId = AtomicLong()
    }
}

/**
 * One process per command, without a tty (an app cannot open `/dev/ptmx`; kish is for that). The working directory and
 * exports are carried on this side so `cd` and `export` behave like a session.
 */
class ShellSession(
    private val hasServer: () -> Boolean = ShizukuStateMachine::isRunning,
    private val newProcess: (List<String>) -> Process = { Shizuku.newProcess(it) },
) {

    @Volatile
    var cwd: String = DEFAULT_CWD
        private set

    /** Replaced whole, as a command on its own thread may read it meanwhile. */
    private val exports = AtomicReference(emptyMap<String, String>())

    @Volatile private var running: Process? = null

    fun stop() {
        val _ = runCatching { running?.destroy() }
    }

    private fun script(command: String, exports: Map<String, String>, mayBeRoot: Boolean): String = buildString {
        // Asked in the process itself, and first: whatever server it came from, it knows who it is.
        if (!mayBeRoot)
            append("if [ \"$(id -u)\" = 0 ]; then echo ").append(quote(ROOT_NOT_ALLOWED)).append(" >&2; exit 1; fi\n")
        exports.forEach { (name, value) ->
            append("export ").append(name).append('=').append(quote(value)).append('\n')
        }
        // A vanished directory must not swallow the command.
        append("cd ")
            .append(quote(cwd))
            .append(" 2>/dev/null || echo ")
            .append(quote("sh: cannot enter $cwd"))
            .append(" >&2\n")
        append(command)
    }

    /**
     * Blocking. The exit code, or -1 when it could not run or was stopped. Without [mayBeRoot] it does nothing on a
     * server that runs as root, which may come after the command was allowed.
     */
    fun run(command: String, mayBeRoot: Boolean = true, sink: (ShellLine) -> Unit): Int =
        run(command, exports.get(), mayBeRoot, sink)

    // Shizuku.newProcess rethrows remote failures as RuntimeException, and any failure belongs
    // in the transcript rather than in a crash.
    @Suppress("TooGenericExceptionCaught")
    private fun run(
        command: String,
        exports: Map<String, String>,
        mayBeRoot: Boolean,
        sink: (ShellLine) -> Unit,
    ): Int {
        if (!hasServer()) {
            sink(ShellLine("Shizuku is not running.", ERROR))
            return -1
        }
        return try {
            val process = newProcess(listOf("sh", "-c", script(command, exports, mayBeRoot)))

            running = process
            // Separately, or a full pipe on one blocks the process.
            val out = pump(process.inputStream.bufferedReader(), OUTPUT, sink)
            val err = pump(process.errorStream.bufferedReader(), ERROR, sink)

            val code = process.waitFor()
            out.join()
            err.join()
            val stopped = runCatching { process.exitValue() }.isFailure
            val _ = runCatching { process.destroy() }
            running = null
            if (stopped) -1 else code
        } catch (e: Exception) {
            Log.event(ShellEvent(SESSION_COMMAND_FAILED, error = ErrorClass.of(e)))
            sink(ShellLine(e.message ?: e.javaClass.simpleName, ERROR))
            running = null
            -1
        }
    }

    /** Nothing of Shizuku's is ever written there: apps scan shared storage for signs of it. */
    // The path is resolved by the shell, as the shell user, not by this app.
    @SuppressLint("SdCardPath")
    fun openInPreferredDirectory(): String {
        // Nobody was asked for this. An export can run a command of its own, such as TMOUT='a[$(id)]' in Android's sh.
        if (hasServer() && !cd("/sdcard", exports = emptyMap(), mayBeRoot = true)) {
            cd(DEFAULT_CWD, exports = emptyMap(), mayBeRoot = true)
        }
        return cwd
    }

    /** Resolved by the shell, so `..`, `~` and symlinks are its business. */
    fun cd(target: String, mayBeRoot: Boolean): Boolean = cd(target, exports.get(), mayBeRoot)

    private fun cd(target: String, exports: Map<String, String>, mayBeRoot: Boolean): Boolean {
        val printed = StringBuilder()
        val code =
            run("cd $target && pwd", exports, mayBeRoot) { line ->
                if (line.kind == OUTPUT) printed.append(line.text).append('\n')
            }
        val resolved = printed.toString().trim()
        if (code != 0 || resolved.isEmpty()) return false
        cwd = resolved
        return true
    }

    /** Not `cd /system && ls`, whose `cd` belongs to that command's own shell. */
    fun isPlainCd(command: String): Boolean = CD.matches(command)

    fun cdTarget(command: String): String =
        CD.matchEntire(command)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "/"

    fun export(assignment: String): Boolean {
        val match = EXPORT.matchEntire(assignment) ?: return false
        val value = match.groupValues[2].trim().removeSurrounding("\"").removeSurrounding("'")
        val _ = exports.updateAndGet { it + (match.groupValues[1] to value) }
        return true
    }

    private fun pump(
        reader: BufferedReader,
        kind: ShellLine.Kind,
        sink: (ShellLine) -> Unit,
    ): Thread =
        Thread {
                try {
                    reader.useLines { lines -> lines.forEach { sink(ShellLine(it, kind)) } }
                } catch (_: IOException) {
                    // The stream ends this way when the process is stopped.
                }
            }
            .apply {
                isDaemon = true
                start()
            }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    companion object {
        private const val DEFAULT_CWD = "/data/local/tmp"

        private const val ROOT_NOT_ALLOWED = "Shizuku runs as root since this was allowed."

        private val EXPORT = Regex("""^\s*export\s+([A-Za-z_][A-Za-z0-9_]*)=(.*)$""")

        private val CD = Regex("""^\s*cd(?:\s+([^\s;&|<>()]+))?\s*$""")
    }
}
