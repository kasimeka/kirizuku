package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable

/** One entry of the filesystem, which stays the same one whatever takes its place on its path. */
internal interface PathStep<out Self : PathStep<Self>> : Closeable {
    /** Where this leads when it is a link, or null. */
    val link: Link?

    /** What has this [name] here, where `..` is the folder above. A link is not followed. */
    fun child(name: String): Self

    /**
     * @param target from the root on.
     * @param isSafe nobody but the system can have put it there.
     */
    data class Link(val target: String, val isSafe: Boolean)
}

/** As many as Linux follows. */
private const val LINKS_MAX = 40

/**
 * The entry at [path], walked to from [root] name by name. Only the system's own links are followed: root goes where it
 * was told to, not where the owner of a folder on the way points it.
 */
internal fun <Step : PathStep<Step>> walkTo(path: String, root: () -> Step): Step {
    val left = ArrayDeque(namesOf(path))
    var links = 0
    var here = root()
    while (left.isNotEmpty()) {
        val next = here.use { it.child(left.removeFirst()) }
        val link = next.link
        if (link == null) {
            here = next
            continue
        }
        next.close()
        if (!link.isSafe) throw SecurityException("a link on the way to $path is not followed")
        check(++links <= LINKS_MAX) { "too many links on the way to $path" }
        left.addAll(0, namesOf(link.target))
        here = root()
    }
    return here
}

private fun namesOf(path: String): List<String> = path.split('/').filter { it.isNotEmpty() && it != "." }

/** An open entry of the device. */
internal class HeldPath
private constructor(private val opened: ParcelFileDescriptor, override val link: PathStep.Link?) : PathStep<HeldPath> {
    /** Leads to this very entry. */
    val at = "/proc/self/fd/${opened.fd}"

    /** Where it lies, with no link in it. */
    val real: String
        get() = Os.readlink(at)

    override fun child(name: String): HeldPath {
        val entry = "$at/$name"
        val child = DeviceFolder.opened(entry, O_PATH or OsConstants.O_NOFOLLOW)
        return try {
            val isLink = OsConstants.S_ISLNK(Os.fstat(child.fileDescriptor).st_mode)
            HeldPath(child, if (isLink) linkAt(entry) else null)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            child.close()
            throw e
        }
    }

    private fun linkAt(entry: String): PathStep.Link {
        val folder = Os.fstat(opened.fileDescriptor)
        val target = Os.readlink(entry)
        return PathStep.Link(
            target = if (target.startsWith('/')) target else "${real.trimEnd('/')}/$target",
            isSafe = folder.st_uid in SYSTEM_UIDS && folder.st_mode and OsConstants.S_IWOTH == 0,
        )
    }

    override fun close() = opened.close()

    companion object {
        /** The same on each processor type; Android does not name it. */
        private const val O_PATH = 0x200000
        private const val ROOT_UID = 0
        private const val SYSTEM_UID = 1000
        private val SYSTEM_UIDS = setOf(ROOT_UID, SYSTEM_UID)

        /** What [path] leads to, for reading: through any link, as a person expects who opens one. */
        fun following(path: String): HeldPath = HeldPath(DeviceFolder.opened(path, O_PATH), link = null)

        /**
         * What [path] leads to, for a change. The shell follows any link, as it can do no more there than who made it.
         */
        fun forChange(path: String): HeldPath =
            if (Os.geteuid() == ROOT_UID) walkTo(path) { following("/") } else following(path)
    }
}
