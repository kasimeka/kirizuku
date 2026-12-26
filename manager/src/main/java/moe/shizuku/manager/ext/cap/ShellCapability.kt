package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.text.Html
import kotlin.concurrent.thread
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.shell.ShellLine
import moe.shizuku.manager.toolbox.shell.ShellCommands
import moe.shizuku.manager.toolbox.shell.ShellContinuity
import moe.shizuku.manager.toolbox.shell.ShellHostCommands
import moe.shizuku.manager.toolbox.shell.ShellSuggestions
import moe.shizuku.manager.toolbox.shell.SuggestionSource
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.sharedApps
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

/**
 * Capability provider for `shell` interactive sessions, output polling, command suggestions, and template search.
 * History, bookmarks, clipboard, file save, package listing, and template substitution live in Lua.
 */
class ShellCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.SHELL
    override val sliceName: String = "shell"

    private val activeRuns = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile private var suggestionSource: SuggestionSource? = null

    override fun requiresRuntimeGrant(method: String): Boolean = method in setOf("submit", "stop")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "init_session" -> {
                val running = ShizukuStateMachine.isRunning()
                val uid = if (running) runCatching { Shizuku.requireServer().uid }.getOrDefault(-1) else -1
                if (ShellContinuity.lines.isEmpty()) {
                    feed(ShellLine(context.getString(R.string.shell_intro), ShellLine.Kind.INFO))
                    ShellContinuity.session.openInPreferredDirectory()
                }
                val snap = ShellContinuity.lines.toList()
                LuaValue.map(
                    "uid" to LuaValue.of(uid),
                    "running" to LuaValue.Bool((activeRuns.get() > 0)),
                    "shizuku_running" to LuaValue.Bool(running),
                    "cwd" to LuaValue.of(ShellContinuity.session.cwd),
                    "cursor" to LuaValue.of(snap.size),
                    "lines" to LuaValue.Array(snap.mapIndexed(::lineToLua)),
                )
            }
            "poll" -> {
                drainIncoming()
                val cursor = m["cursor"].asIntOrNull() ?: 0
                val snap = ShellContinuity.lines.toList()
                val start = cursor.coerceIn(0, snap.size)
                val delta = snap.subList(start, snap.size)
                val running = ShizukuStateMachine.isRunning()
                val uid = if (running) runCatching { Shizuku.requireServer().uid }.getOrDefault(-1) else -1
                LuaValue.map(
                    "uid" to LuaValue.of(uid),
                    "running" to LuaValue.Bool((activeRuns.get() > 0)),
                    "shizuku_running" to LuaValue.Bool(running),
                    "cwd" to LuaValue.of(ShellContinuity.session.cwd),
                    "cursor" to LuaValue.of(snap.size),
                    "total" to LuaValue.of(snap.size),
                    "lines" to LuaValue.Array(delta.mapIndexed { i, line -> lineToLua(start + i, line) }),
                )
            }
            "submit" -> {
                val raw = m["command"].asStrOrNull().orEmpty()
                val dropped = ShellSuggestions.withoutAdbPrefix(raw)
                val hadAdb = dropped != null
                val command = unquoted((dropped ?: raw).trim())
                if (command.isBlank()) {
                    return LuaValue.map("ok" to LuaValue.Bool(false))
                }
                if (command == "clear") {
                    ShellContinuity.lines.clear()
                    return LuaValue.map(
                        "ok" to LuaValue.Bool(true),
                        "cleared" to LuaValue.Bool(true),
                        "cwd" to LuaValue.of(ShellContinuity.session.cwd),
                    )
                }
                if (hadAdb) {
                    feed(ShellLine(context.getString(R.string.shell_adb_prefix_dropped), ShellLine.Kind.INFO))
                }
                val session = ShellContinuity.session
                feed(ShellLine("${session.cwd} $ $command", ShellLine.Kind.COMMAND))
                val hintRes = ShellHostCommands.hintFor(command)
                when {
                    session.isPlainCd(command) -> {
                        val target =
                            command.removePrefix("cd").trim().ifBlank { Environment.getExternalStorageDirectory().path }
                        thread(name = "kiri-shell-cd") {
                            if (!session.cd(target)) {
                                feed(ShellLine("cd: no such directory: $target", ShellLine.Kind.ERROR))
                            }
                        }
                    }
                    command.startsWith("export ") && session.export(command) -> {
                        feed(ShellLine("exported ${command.removePrefix("export ").trim()}", ShellLine.Kind.INFO))
                    }
                    command == "exit" -> {
                        feed(ShellLine(context.getString(R.string.shell_exit_note), ShellLine.Kind.INFO))
                    }
                    hintRes != null -> {
                        val rawHtml = context.getString(hintRes)
                        val plain = Html.fromHtml(rawHtml, Html.FROM_HTML_MODE_LEGACY).toString()
                        feed(ShellLine(plain, ShellLine.Kind.INFO))
                    }
                    else -> {
                        thread(name = "kiri-shell-run") {
                            activeRuns.incrementAndGet()
                            try {
                                val code = session.run(command, ::feed)
                                if (code != 0) {
                                    feed(ShellLine("exit $code", ShellLine.Kind.EXIT))
                                }
                            } finally {
                                activeRuns.decrementAndGet()
                            }
                        }
                    }
                }
                LuaValue.map(
                    "ok" to LuaValue.Bool(true),
                    "cleared" to LuaValue.Bool(false),
                    "cwd" to LuaValue.of(session.cwd),
                )
            }
            "stop" -> {
                ShellContinuity.session.stop()
                LuaValue.Bool(true)
            }
            "clear_output" -> {
                ShellContinuity.lines.clear()
                LuaValue.Bool(true)
            }
            "suggestions" -> {
                val input = m["input"].asStrOrNull().orEmpty()
                val src = loadSuggestions()
                LuaValue.Array(
                    ShellSuggestions.forInput(input, src).map { s ->
                        LuaValue.map(
                            "label" to LuaValue.of(s.label),
                            "detail" to LuaValue.of(s.detail),
                            "insert" to LuaValue.of(s.insert),
                            "kind" to LuaValue.of(s.kind.name.lowercase()),
                        )
                    }
                )
            }
            "insert_suggestion" -> {
                val input = m["input"].asStrOrNull().orEmpty()
                val insert = m["insert"].asStrOrNull().orEmpty()
                LuaValue.of(ShellSuggestions.insertInto(input, insert))
            }
            "library_search" -> {
                val query = m["query"].asStrOrNull().orEmpty()
                LuaValue.Array(
                    ShellCommands.search(query).map { c ->
                        val vars = ShellCommands.variablesOf(c.command)
                        LuaValue.map(
                            "command" to LuaValue.of(c.command),
                            "description" to LuaValue.of(c.description),
                            "variables" to
                                LuaValue.Array(
                                    vars.map { v ->
                                        LuaValue.map(
                                            "name" to LuaValue.of(v),
                                            "is_package" to LuaValue.Bool(ShellCommands.isPackageVariable(v)),
                                        )
                                    }
                                ),
                        )
                    }
                )
            }
            else -> throw IllegalArgumentException("unknown shell method: $method")
        }
    }

    private fun loadSuggestions(): SuggestionSource {
        suggestionSource?.let { return it }
        val installed = sharedApps(UserApps.installed(context, PackageManager.GET_PERMISSIONS), UserId.self()).map { it.info }
        return ShellSuggestions.from(context.packageManager, installed).also { suggestionSource = it }
    }

    private fun feed(line: ShellLine) {
        synchronized(ShellContinuity.lines) {
            ShellContinuity.lines.add(line)
            while (ShellContinuity.lines.size > MAX_LINES) {
                ShellContinuity.lines.removeAt(0)
            }
        }
    }

    private fun drainIncoming() {
        while (true) {
            val next = ShellContinuity.incoming.tryReceive().getOrNull() ?: break
            feed(next)
        }
    }

    private fun unquoted(raw: String): String =
        if (raw.length >= 2 && ((raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith('\'') && raw.endsWith('\'')))) {
            raw.substring(1, raw.length - 1)
        } else {
            raw
        }

    private fun lineToLua(index: Int, line: ShellLine): LuaValue =
        LuaValue.map(
            "id" to LuaValue.of(index.toString()),
            "text" to LuaValue.of(line.text),
            "kind" to LuaValue.of(line.kind.name.lowercase()),
        )

    private companion object {
        const val MAX_LINES = 2_000
    }
}
