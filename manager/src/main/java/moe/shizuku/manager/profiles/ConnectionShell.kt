package moe.shizuku.manager.profiles

import moe.shizuku.manager.manage.OpMode
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

private const val OP = "INTERACT_ACROSS_PROFILES"
private const val MARK = "#copy "
private const val LISTED = "package:"

/** What one command line names at most. */
private const val COPIES_PER_COMMAND = 64

/** Whether Android lets one copy of an app act on the other side. */
enum class CopyState {
    ALLOWED,
    NOT_ALLOWED,
}

/** Reads and sets which apps Android lets act on the other side. Blocking. */
class ConnectionShell(private val shell: Shell = ShizukuShell) {
    /** Without those of [copies] that Android gave no answer for. */
    fun states(copies: Collection<UserPackage>): Map<UserPackage, CopyState> =
        copies
            .chunked(COPIES_PER_COMMAND)
            .flatMap { some ->
                val command =
                    some.joinToString("; ") {
                        "echo '$MARK${it.user.value}:${it.packageName}'; ${it.op("get")} 2>&1"
                    }
                parseStates(shell.output(command).orEmpty()).toList()
            }
            .toMap()

    /** Which of [copies] are allowed, or null when Android did not answer for all of them. */
    fun allowed(copies: Collection<UserPackage>): Set<UserPackage>? {
        val states = states(copies)
        return if (states.keys.containsAll(copies)) states.filterValues { it == CopyState.ALLOWED }.keys else null
    }

    /** The apps of each of [users], without those that Android gave no answer for. */
    fun installed(users: Set<UserId>): Map<UserId, Set<String>> =
        users
            .associateWith { user ->
                val lines = shell.output("pm list packages ${user.shellArg()}").orEmpty().lines()
                lines.filter { it.startsWith(LISTED) }.mapTo(mutableSetOf()) { it.removePrefix(LISTED).trim() }
            }
            .filterValues { it.isNotEmpty() }

    /** False when the phone did not take it. */
    fun allow(copies: Collection<UserPackage>): Boolean {
        val _ = shell.ok(copies.joinToString("; ") { it.op("set", "--uid", OpMode.ALLOW) })
        return allowed(copies)?.containsAll(copies) == true
    }

    /** Ends what no extension wants any more. What could not be ended stays due. */
    fun settle(all: AppConnections, isThere: (NumberedUser) -> Boolean): AppConnections {
        val ending = all.ending(isThere)
        // Another app may have allowed the package alone.
        val commands = ending.flatMap {
            listOf(it.app.op("set", "--uid", OpMode.DEFAULT), it.app.op("set", "", OpMode.DEFAULT))
        }
        commands.chunked(COPIES_PER_COMMAND).forEach {
            val _ = shell.ok(it.joinToString("; "))
        }
        val states = states(ending.map { it.app })
        return all.ended(left = ending.filterTo(mutableSetOf()) { states[it.app] in NOT_ENDED })
    }

    private fun UserPackage.op(verb: String, target: String = "", mode: OpMode? = null): String =
        listOf("cmd appops", verb, user.shellArg(), target, packageName, OP, mode?.id.orEmpty())
            .filter(String::isNotEmpty)
            .joinToString(" ")

    companion object {
        /** No answer is none of them. */
        private val NOT_ENDED = setOf(CopyState.ALLOWED, null)

        /** Of a copy that only an error was printed for, nothing is known. */
        internal fun parseStates(output: String): Map<UserPackage, CopyState> =
            output
                .split(MARK)
                .drop(1)
                .mapNotNull { block ->
                    val copy = UserPackage.parse(block.lineSequence().first().trim(), PERSONAL)
                    val state = stateOf(block.lines().drop(1))
                    if (copy == null || state == null) null else copy to state
                }
                .toMap()

        private fun stateOf(lines: List<String>): CopyState? {
            val modes = lines.filter { "$OP:" in it }.map(::modeOf)
            // The app's mode counts before the package's, and a default leaves it to the next.
            val mode = modes.firstOrNull { it != OpMode.DEFAULT }
            return when {
                mode == OpMode.ALLOW -> CopyState.ALLOWED
                modes.isNotEmpty() || lines.any { line -> NOTHING_SET.any { it in line } } -> CopyState.NOT_ALLOWED
                else -> null
            }
        }

        /** What Android says of a copy without modes, and of one that is not there. */
        private val NOTHING_SET = listOf("No operations.", "No UID for")

        private fun modeOf(line: String): OpMode =
            OpMode.from(line.substringAfter("$OP:").trim().substringBefore(';').substringBefore(' '))
    }
}
