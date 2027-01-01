package moe.shizuku.manager.ext.api

import android.annotation.SuppressLint
import java.io.File
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.files.FsPath
import moe.shizuku.manager.files.PrivilegedFiles

/** What a call does with a path. */
internal enum class Reach {
    /** Looks at the entry itself, or lists the folder. */
    LOOK,
    /** Reads all that lies in it. */
    READ_ALL,
    CHANGE,
}

@SuppressLint("SdCardPath") // The path that the user types, and not where this app keeps anything.
private val SHARED = listOf("/storage", "/sdcard", "/data/local/tmp")

/** Anyone may look at most of these, and ADB at all of them. */
private val SYSTEM = listOf("/system", "/system_ext", "/product", "/vendor", "/odm", "/apex")

/** Whether [path] is where only root gets, so that the user is asked for that by itself. */
internal fun isForRoot(path: String, reach: Reach): Boolean {
    val normal = FsPath.normalize(path)
    fun List<String>.hold() = any { normal == it || normal.startsWith("$it/") }
    return when {
        SHARED.hold() -> false
        reach == Reach.CHANGE -> true
        normal == "/" -> reach == Reach.READ_ALL
        else -> !SYSTEM.hold()
    }
}

/** Asked of the process that opens it: the app does not see where a link in a folder that is closed to it leads. */
private fun realPathOf(path: String): String =
    runCatching { PrivilegedFiles.realPath(path) }.getOrNull()
        ?: runCatching { File(path).canonicalPath }.getOrDefault(path)

/** [own], and the one for root's files when the server is root and one of [paths], or what it leads to, needs it. */
internal fun needsOf(own: Capability, paths: List<Pair<String, Reach>>): Set<Capability> {
    val isRootNeeded =
        isServerRoot() &&
            paths.any { (path, reach) ->
                isForRoot(path, reach) || isForRoot(realPathOf(path), reach)
            }
    return if (isRootNeeded) setOf(own, Capability.FILES_ROOT) else setOf(own)
}
