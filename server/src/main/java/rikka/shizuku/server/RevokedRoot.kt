package rikka.shizuku.server

import java.io.File
import java.io.IOException

/**
 * The uids that lost root while no server that runs as root was there to be told. The manager leaves them here with the
 * command that starts one: told only afterwards, an app could still use root until then.
 */
object RevokedRoot {
    private const val PATH = "/data/adb/kirizuku.revoked"

    /** The command for a root shell that leaves [uids], in place of those left before. */
    fun leave(uids: Set<Int>): String = if (uids.isEmpty()) "rm -f $PATH" else "echo ${uids.joinToString(" ")} > $PATH"

    /** Null for an empty file: nobody is left by removing it, and a full disk cuts a list off. */
    fun parse(left: String): Set<Int>? =
        left.split(' ', '\n').mapNotNull { it.toIntOrNull() }.toSet().takeIf { it.isNotEmpty() }

    /** Null when somebody was left that cannot be read. */
    fun read(file: File = File(PATH)): Set<Int>? =
        try {
            if (file.exists()) parse(file.readText()) else emptySet()
        } catch (_: IOException) {
            null
        }

    internal fun forget() {
        val _ = File(PATH).delete()
    }
}
