package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.shell.ShellCommands
import moe.shizuku.manager.toolbox.shell.ShellSuggestions
import moe.shizuku.manager.toolbox.shell.ShellTerminal
import rikka.shizuku.Shizuku

private const val COMMAND_LENGTH_MAX = 64 * 1024

/** A terminal per extension: what one runs and prints, another does not see. */
internal fun shellApi(app: Context): ApiNamespace =
    apiNamespace("shell") {
        on("open") {
            val terminal = ShellTerminal.of(app, owner)
            terminal.open()
            terminal.reading(from = 0)
        }
        onFollowed("output", { ShellTerminal.of(app, owner).followed }) {
            ShellTerminal.of(app, owner).reading(from = args.int("next", 0..Int.MAX_VALUE))
        }
        on("run") {
            val command = args.text("command", COMMAND_LENGTH_MAX)
            val terminal = ShellTerminal.of(app, owner)
            when (terminal.submit(command, mayBeRoot = context.level == PermissionLevel.ROOT)) {
                ShellTerminal.Submitted.NOTHING_TO_RUN -> refuse(ApiErrorCode.INVALID, "'command' must hold a command")
                ShellTerminal.Submitted.STARTED -> record("cleared" to false.lua())
                ShellTerminal.Submitted.CLEARED -> record("cleared" to true.lua())
            }
        }
        on("stop") {
            ShellTerminal.of(app, owner).stop()
            LuaValue.Nil
        }
        on("clear") {
            ShellTerminal.of(app, owner).transcript.clear()
            LuaValue.Nil
        }
        on("suggestions") {
            ShellSuggestions.forInput(args.text("input", COMMAND_LENGTH_MAX), ShellSuggestions.installed(app)).lua {
                record(
                    "label" to it.label.lua(),
                    "detail" to it.detail.lua(),
                    "insert" to it.insert.lua(),
                    "kind" to it.kind.name.lowercase().lua(),
                )
            }
        }
        on("complete") {
            ShellSuggestions.insertInto(args.text("input", COMMAND_LENGTH_MAX), args.text("insert")).lua()
        }
        on("library") {
            ShellCommands.search(args.textOrNull("query").orEmpty()).pageOf(args.page(LIST_ROWS_MAX)) { entry ->
                record(
                    "command" to entry.command.lua(),
                    "description" to entry.description.lua(),
                    "variables" to
                        ShellCommands.variablesOf(entry.command).lua { name ->
                            record("name" to name.lua(), "is_package" to ShellCommands.isPackageVariable(name).lua())
                        },
                )
            }
        }
    }

private fun ShellTerminal.reading(from: Int): LuaValue {
    val reading = transcript.read(from)
    val shizukuRunning = isShizukuRunning()
    return record(
        "uid" to (if (shizukuRunning) runCatching { Shizuku.requireServer().uid }.getOrNull() else null)?.lua(),
        "running" to running.lua(),
        "shizuku_running" to shizukuRunning.lua(),
        "cwd" to cwd.lua(),
        "next" to reading.next.lua(),
        "lines" to
            reading.lines.lua { (id, line) ->
                record("id" to id.lua(), "text" to line.text.lua(), "kind" to line.kind.name.lowercase().lua())
            },
    )
}
