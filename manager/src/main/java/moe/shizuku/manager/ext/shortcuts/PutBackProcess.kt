package moe.shizuku.manager.ext.shortcuts

import java.io.IOException
import moe.shizuku.manager.utils.newShellProcess

/**
 * Puts the phone's own delay back when this app or the server is gone, and nobody else could. It is a process of the
 * shell, told each time what to put back, which acts once its input ends: every way that either side ends closes that.
 */
internal class PutBackProcess private constructor(private val process: Process) : AutoCloseable {
    /** @param before null when the action was not made to wait */
    fun remember(before: SystemAction.Delay?) {
        try {
            process.outputStream.write("${before?.let(SystemAction.Delay::wire).orEmpty()}\n".toByteArray())
            process.outputStream.flush()
        } catch (_: IOException) {
            // It ended with the server, and has put the delay back.
        }
    }

    override fun close() {
        val _ = runCatching { process.outputStream.close() }
        val _ = runCatching { process.destroy() }
    }

    companion object {
        /** Returns once it waits for its input: ended before that, it would put nothing back. */
        fun start(action: SystemAction): PutBackProcess? {
            val process = newShellProcess(putBackAtEndCommand(action)) ?: return null
            val _ = runCatching { process.inputStream.read() }
            return PutBackProcess(process)
        }
    }
}

/** What waits is a child, since the server ends the command itself together with its input. */
internal fun putBackAtEndCommand(action: SystemAction): String {
    val name = "${action.namespace} ${action.key}"
    val default = SystemAction.Delay.wire(SystemAction.Delay.Default)
    return "exec 3<&0; (" +
        " echo; exec >/dev/null 2>&1; before=; while read -r line; do before=\$line; done;" +
        " [ -n \"\$before\" ] || exit;" +
        " [ \"\$(device_config get $name)\" = ${SystemAction.Delay.wire(SystemAction.WAIT)} ] || exit;" +
        " if [ \"\$before\" = $default ]; then device_config delete $name;" +
        " else device_config put $name \"\$before\"; fi" +
        " ) <&3 & exec 3<&-; wait"
}
