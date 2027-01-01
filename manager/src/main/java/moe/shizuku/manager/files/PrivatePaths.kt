package moe.shizuku.manager.files

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import moe.shizuku.manager.ShizukuApplication

/**
 * This app's own data and what the server keeps, which hold what the user allowed each extension and app: a file
 * operation for an extension that reached them could grant itself everything.
 */
class PrivatePaths(packageName: String) {
    private val roots =
        Regex(
            ("/data/(data|user/\\d+|user_de/\\d+)/P|/data_mirror/data_[a-z]+/[^/]+/\\d+/P|" +
                    "/mnt/expand/[^/]+/user(_de)?/\\d+/P|" +
                    "/data/adb/\\.?kirizuku\\.[^/]*|" +
                    "(/data/user_de|/data_mirror/data_de/[^/]+)/0/com\\.android\\.shell/(shizuku|kirizuku)[^/]*")
                .replace("P", Regex.escape(packageName))
        )

    /** Whether [path] is private, lies in what is, or leads there through another process's view of the system. */
    fun covers(path: String): Boolean {
        val normal = FsPath.normalize(path)
        return PROCESS_VIEW.containsMatchIn(normal) ||
            generateSequence(normal) { FsPath.parentOf(it) }.any(roots::matches)
    }

    /** [covers] for a walk that comes from outside: cheap enough to ask of each file. */
    fun startsAt(path: String): Boolean = roots.matches(path)

    /** Whether an operation on all of [path] would take private data along. */
    fun liesAround(path: String): Boolean = FsPath.normalize(path) in AROUND || ANY_USER.matches(FsPath.normalize(path))

    companion object {
        private val PROCESS_VIEW = Regex("^/proc/([^/]+/)+(root|cwd|fd|map_files)(/|$)")
        private val AROUND =
            setOf("/", "/data", "/data/data", "/data/user", "/data/user_de", "/data_mirror", "/mnt", "/mnt/expand") +
                setOf("/data/adb", "/data/user_de/0/com.android.shell")
        private val ANY_USER =
            Regex(
                "/data_mirror/data_de/[^/]+/0/com\\.android\\.shell|/data/user(_de)?/\\d+|/data_mirror/data_[a-z]+(/[^/]+(/\\d+)?)?|/mnt/expand/[^/]+(/user(_de)?(/\\d+)?)?"
            )

        private val own by lazy { PrivatePaths(ShizukuApplication.appContext.packageName) }

        fun isOwnRoot(path: String): Boolean = own.startsAt(path)

        fun isInside(path: String): Boolean {
            val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
            return own.covers(path) || own.covers(canonical)
        }

        @Throws(IOException::class)
        fun requireOutside(path: String) {
            if (isInside(path)) throw AccessDeniedException(null, null, "$path belongs to this app")
        }

        @Throws(IOException::class)
        fun requireApart(path: String) {
            requireOutside(path)
            val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
            if (own.liesAround(path) || own.liesAround(canonical))
                throw AccessDeniedException(null, null, "$path holds the data of this app")
        }
    }
}
