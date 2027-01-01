package moe.shizuku.manager.files

import kirizuku.log.ShellUser

/** Who the file service is where the shell's processes decide what a path leads to. */
internal interface ShellIdentity {
    /** Does [work], which must start no thread and no process, as the shell user. */
    fun <T> act(work: () -> T): T
}

internal object RealShell : ShellIdentity {
    override fun <T> act(work: () -> T): T = ShellUser.act(work)
}

private val SHELL_FOLDER = listOf("data", "local", "tmp")

/**
 * Whether [path] leads through the shell's folder, where each of the shell's processes may put a link in the place of
 * anything. One that leaves the folder again with `..` counts, as it leaves from where such a link leads.
 */
internal fun leadsThroughShellFolder(path: String): Boolean =
    path
        .split('/')
        .runningFold(emptyList<String>()) { walked, name ->
            when (name) {
                "",
                "." -> walked
                ".." -> walked.dropLast(1)
                else -> walked + name
            }
        }
        .any { it == SHELL_FOLDER }
