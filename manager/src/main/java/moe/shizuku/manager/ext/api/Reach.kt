package moe.shizuku.manager.ext.api

import android.annotation.SuppressLint
import java.io.File
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.files.FsPath
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.files.UserStoragePath
import moe.shizuku.manager.users.UserId

/** What a call does with a path. */
internal enum class Reach {
    /** Looks at the entry itself, or lists the folder. */
    LOOK,
    /** Reads the names of all that the server itself finds in it, which is nothing of another user. */
    SEARCH,
    /** Reads all that lies in it. */
    READ_ALL,
    CHANGE,
}

@SuppressLint("SdCardPath") // The path that the user types, and not where this app keeps anything.
private val SHARED = listOf("/storage", "/sdcard", "/data/local/tmp")

/** What holds the storages of all users, under each of its names. Only root gets into most of them. */
private val ABOVE_STORAGES =
    Regex(
        "/|/storage(/emulated)?|/data(/media)?|/mnt(/(user|runtime|pass_through|installer|androidwritable)(/[^/]+(/emulated)?)?)?"
    )

/** Anyone may look at most of these, and ADB at all of them. */
private val SYSTEM = listOf("/system", "/system_ext", "/product", "/vendor", "/odm", "/apex")

/** Whether [path] is where only root gets, so that the user is asked for that by itself. */
internal fun isForRoot(path: String, reach: Reach): Boolean {
    val normal = FsPath.normalize(path)
    fun List<String>.hold() = any { normal == it || normal.startsWith("$it/") }
    return when {
        SHARED.hold() -> false
        reach == Reach.CHANGE -> true
        normal == "/" -> reach != Reach.LOOK
        else -> !SYSTEM.hold()
    }
}

/** Asked of the process that opens it: the app does not see where a link in a folder that is closed to it leads. */
private fun realPathOf(path: String): String =
    runCatching { PrivilegedFiles.realPath(path) }.getOrNull()
        ?: runCatching { File(path).canonicalPath }.getOrDefault(path)

/** [own], and with it what one of [paths], or what it leads to, needs beside. */
internal fun needsOf(own: Capability, paths: List<Pair<String, Reach>>): Set<Capability> =
    needsOf(
        own,
        paths + paths.map { (path, reach) -> realPathOf(path) to reach },
        isServerRoot(),
        UserId.self(),
    )

/** For a picture of [path] on the extension's screen, which is drawn meanwhile: it asks no other process. */
internal fun needsToShow(path: String): Set<Capability> =
    needsOf(Capability.FILES_READ, listOf(path to Reach.LOOK), isRoot = false, UserId.self())

internal fun needsOf(
    own: Capability,
    reached: List<Pair<String, Reach>>,
    isRoot: Boolean,
    self: UserId,
): Set<Capability> =
    setOfNotNull(
        own,
        Capability.FILES_ROOT.takeIf { isRoot && reached.any { (path, reach) -> isForRoot(path, reach) } },
        Capability.FILES_PROFILES.takeIf { reached.any { (path, reach) -> isForProfiles(path, reach, self) } },
    )

/** A change in a folder above the storages names paths of its own below it, as an archive does. */
private fun isForProfiles(path: String, reach: Reach, self: UserId): Boolean =
    UserStoragePath.ownerOf(path)?.let { it != self } == true ||
        ((reach == Reach.READ_ALL || reach == Reach.CHANGE) && ABOVE_STORAGES.matches(FsPath.normalize(path)))
