package moe.shizuku.manager.toolbox.shell

import android.content.Context
import android.os.Environment
import android.text.Html
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.api.Changes
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.shell.ShellLine
import moe.shizuku.manager.shell.ShellSession

/** The newest [LINES_MAX] lines, each numbered once and for all, so that a reader can ask for what came after one. */
class ShellTranscript {
    data class Numbered(val id: Int, val line: ShellLine)

    data class Reading(val lines: List<Numbered>, val next: Int)

    private val lines = ArrayDeque<Numbered>()
    private var next = 0

    val changes = Changes()

    fun add(line: ShellLine) {
        keep(line)
        changes.mark()
    }

    @Synchronized
    private fun keep(line: ShellLine) {
        lines.addLast(Numbered(next, line))
        next += 1
        if (lines.size > LINES_MAX) lines.removeFirst()
    }

    @Synchronized fun clear() = lines.clear()

    /** Lines [from] and later that are still held. */
    @Synchronized fun read(from: Int): Reading = Reading(lines.takeLastWhile { it.id >= from }, next)

    companion object {
        const val LINES_MAX = 2_000
    }
}

/** One extension's shell: its folder, its exports and what it printed, for as long as the app is running. */
class ShellTerminal(private val context: Context) {
    enum class Submitted {
        STARTED,
        CLEARED,
        NOTHING_TO_RUN,
    }

    private val session = ShellSession()
    private val activeRuns = AtomicInteger(0)
    private var opened = false

    val transcript = ShellTranscript()

    val cwd: String
        get() = session.cwd

    /** Until no command runs. */
    val followed = Followed.Changing(transcript.changes) { !running }

    val running: Boolean
        get() = activeRuns.get() > 0

    @Synchronized
    fun open() {
        if (opened) return
        opened = true
        note(R.string.shell_intro)
        session.openInPreferredDirectory()
    }

    fun stop() = session.stop()

    fun submit(raw: String, mayBeRoot: Boolean): Submitted {
        val withoutAdb = ShellSuggestions.withoutAdbPrefix(raw)
        val command = unquoted((withoutAdb ?: raw).trim())
        return when {
            command.isBlank() -> Submitted.NOTHING_TO_RUN
            command == "clear" -> {
                transcript.clear()
                Submitted.CLEARED
            }
            else -> {
                if (withoutAdb != null) note(R.string.shell_adb_prefix_dropped)
                start(command, mayBeRoot)
                Submitted.STARTED
            }
        }
    }

    private fun start(command: String, mayBeRoot: Boolean) {
        transcript.add(ShellLine("${session.cwd} $ $command", ShellLine.Kind.COMMAND))
        val hint = ShellHostCommands.hintFor(command)
        when {
            session.isPlainCd(command) -> inBackground { changeFolder(command, mayBeRoot) }
            command.startsWith("export ") && session.export(command) ->
                transcript.add(ShellLine("exported ${command.removePrefix("export ").trim()}", ShellLine.Kind.INFO))
            command == "exit" -> note(R.string.shell_exit_note)
            hint != null -> {
                val plain = Html.fromHtml(context.getString(hint), Html.FROM_HTML_MODE_LEGACY).toString()
                transcript.add(ShellLine(plain, ShellLine.Kind.INFO))
            }
            else ->
                inBackground {
                    val code = session.run(command, mayBeRoot, transcript::add)
                    if (code != 0) transcript.add(ShellLine("exit $code", ShellLine.Kind.EXIT))
                }
        }
    }

    private fun changeFolder(command: String, mayBeRoot: Boolean) {
        val target = command.removePrefix("cd").trim().ifBlank { Environment.getExternalStorageDirectory().path }
        if (!session.cd(target, mayBeRoot)) {
            transcript.add(ShellLine("cd: no such directory: $target", ShellLine.Kind.ERROR))
        }
    }

    private fun inBackground(work: () -> Unit) {
        activeRuns.incrementAndGet()
        thread(name = "kiri-shell-run", isDaemon = true) {
            try {
                work()
            } finally {
                activeRuns.decrementAndGet()
                transcript.changes.mark()
            }
        }
    }

    private fun note(text: Int) = transcript.add(ShellLine(context.getString(text), ShellLine.Kind.INFO))

    private fun unquoted(raw: String): String =
        if (raw.length >= 2 && raw.first() == raw.last() && raw.first() in "\"'") raw.substring(1, raw.length - 1)
        else raw

    companion object {
        /** One per installed extension that opened a shell. */
        private val terminals = ConcurrentHashMap<String, ShellTerminal>()

        fun of(context: Context, owner: String): ShellTerminal =
            terminals.getOrPut(owner) { ShellTerminal(context.applicationContext) }
    }
}
