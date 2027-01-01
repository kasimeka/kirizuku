package rikka.shizuku.server

import java.io.File
import java.io.IOException

/**
 * The uids that lost root while no server that runs as root was there to be told. The manager leaves them here with the
 * command that starts one: told only afterwards, an app could still use root until then. Each user of the phone has a
 * manager that knows its own losses only, and so a file of its own.
 */
object RevokedRoot {
    private val FOLDER = File("/data/adb")
    private const val NAME = "kirizuku.revoked."

    /** The command for a root shell that leaves [uids], in place of those that the manager of [userId] left before. */
    fun leave(uids: Set<Int>, userId: Int): String {
        val path = File(FOLDER, "$NAME$userId").path
        if (uids.isEmpty()) return "rm -f $path"
        // Whole or not at all, as it takes its name only once written. What cannot be written is left empty: unknown.
        val unfinished = File(FOLDER, ".$NAME$userId").path
        return "echo ${uids.joinToString(" ")} > $unfinished && mv -f $unfinished $path || : > $path"
    }

    /** Null for an empty file: nobody is left by removing it, and a full disk cuts a list off. */
    fun parse(left: String): Set<Int>? =
        left.split(' ', '\n').mapNotNull { it.toIntOrNull() }.toSet().takeIf { it.isNotEmpty() }

    /** Null when somebody was left that cannot be read. */
    fun read(folder: File = FOLDER): Set<Int>? {
        if (!folder.exists()) return emptySet()
        val lists = left(folder) ?: return null
        return lists.fold(emptySet<Int>() as Set<Int>?) { uids, file ->
            val more = readOne(file)
            if (uids == null || more == null) null else uids + more
        }
    }

    private fun readOne(file: File): Set<Int>? =
        try {
            parse(file.readText())
        } catch (_: IOException) {
            null
        }

    private fun left(folder: File): List<File>? = folder.listFiles { _, name -> name.startsWith(NAME) }?.toList()

    internal fun forget() {
        left(FOLDER)?.forEach {
            val _ = it.delete()
        }
    }
}
