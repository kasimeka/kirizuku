package moe.shizuku.manager.files

import kirizuku.log.ShellUser

/** Who the file service is where the shell's processes decide what a path leads to. */
internal interface ShellIdentity {
    /** Does [work], which must start no thread and no process, as the shell user. */
    fun <T> act(work: () -> T): T
}

/** Does [work] on [paths], which must start no thread and no process, as whom they allow. */
internal fun <T> ShellIdentity.reaching(vararg paths: String, work: () -> T): T =
    if (paths.any(::leadsThroughShellFolder)) act(work) else work()

internal object RealShell : ShellIdentity {
    override fun <T> act(work: () -> T): T = ShellUser.act(work)
}

/** Where `pm` can take a package from as well. */
internal val SHELL_TEMPORARY = listOf("data", "local", "tmp")

private val SHELL_FOLDERS =
    listOf(
        SHELL_TEMPORARY,
        listOf("data", "local", "tests"),
        listOf("data", "user_de", "0", "com.android.shell"),
        listOf("data", "user", "0", "com.android.shell"),
        listOf("data", "data", "com.android.shell"),
        // The same two again: "null" is the phone's own storage.
        listOf("data_mirror", "data_de", "null", "0", "com.android.shell"),
        listOf("data_mirror", "data_ce", "null", "0", "com.android.shell"),
    )

/**
 * Whether [path] leads through one of the shell's folders, where each of the shell's processes may put a link in the
 * place of anything. One that leaves the folder again with `..` counts, as it leaves from where such a link leads.
 */
internal fun leadsThroughShellFolder(path: String): Boolean = SHELL_FOLDERS.any { leadsThrough(path, it) }

internal fun leadsThrough(path: String, folder: List<String>): Boolean =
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
        .any { it == folder }
