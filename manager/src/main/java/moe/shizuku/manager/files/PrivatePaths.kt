package moe.shizuku.manager.files

import java.io.File
import java.io.IOException
import moe.shizuku.manager.ShizukuApplication

/**
 * This app's own data, which holds what the user allowed each extension: a file operation for an extension that reached
 * it could grant itself everything.
 */
class PrivatePaths(packageName: String) {
    private val roots =
        Regex(
            "/data/(data|user/\\d+|user_de/\\d+)/P|/data_mirror/data_[a-z]+/[^/]+/\\d+/P|/mnt/expand/[^/]+/user(_de)?/\\d+/P"
                .replace("P", Regex.escape(packageName))
        )

    /** Whether [path] is this app's data, lies in it, or leads there through another process's view of the system. */
    fun covers(path: String): Boolean {
        val normal = FsPath.normalize(path)
        return PROCESS_VIEW.containsMatchIn(normal) ||
            generateSequence(normal) { FsPath.parentOf(it) }.any(roots::matches)
    }

    /** [covers] for a walk that comes from outside: cheap enough to ask of each file. */
    fun startsAt(path: String): Boolean = roots.matches(path)

    /** Whether an operation on all of [path] would take this app's data along. */
    fun liesAround(path: String): Boolean = FsPath.normalize(path) in AROUND || ANY_USER.matches(FsPath.normalize(path))

    companion object {
        private val PROCESS_VIEW = Regex("^/proc/([^/]+/)+(root|cwd|fd|map_files)(/|$)")
        private val AROUND =
            setOf("/", "/data", "/data/data", "/data/user", "/data/user_de", "/data_mirror", "/mnt", "/mnt/expand")
        private val ANY_USER =
            Regex(
                "/data/user(_de)?/\\d+|/data_mirror/data_[a-z]+(/[^/]+(/\\d+)?)?|/mnt/expand/[^/]+(/user(_de)?(/\\d+)?)?"
            )

        private val own by lazy { PrivatePaths(ShizukuApplication.appContext.packageName) }

        fun isOwnRoot(path: String): Boolean = own.startsAt(path)

        fun isInside(path: String): Boolean {
            val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
            return own.covers(path) || own.covers(canonical)
        }

        @Throws(IOException::class)
        fun requireOutside(path: String) {
            if (isInside(path)) throw IOException("$path belongs to this app")
        }

        @Throws(IOException::class)
        fun requireApart(path: String) {
            requireOutside(path)
            val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
            if (own.liesAround(path) || own.liesAround(canonical)) throw IOException("$path holds the data of this app")
        }
    }
}
