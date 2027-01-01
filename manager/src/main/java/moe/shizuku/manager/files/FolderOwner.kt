package moe.shizuku.manager.files

import android.system.ErrnoException
import android.system.Os

internal enum class NewModes(val file: Int, val folder: Int) {
    /** In an app's data, where nobody but its owner needs them. */
    PRIVATE(file = 384, folder = 448), // 0600, 0700
    /** On a system partition, and in a root module that is laid over one: every process reads those. */
    PUBLIC(file = 420, folder = 493), // 0644, 0755
}

/** Who the entries of a folder belong to, which root gives what it makes there: the app could not open it otherwise. */
internal class FolderOwner(
    /** Leads to the folder. */
    val at: String,
    private val uid: Int,
    private val gid: Int,
    private val label: ByteArray?,
    /** For what is new there. */
    val modes: NewModes,
) {
    fun isSameAs(other: FolderOwner?): Boolean =
        other != null && uid == other.uid && gid == other.gid && label.contentEquals(other.label)

    /** [entry] must hold what it leads to, as a link in its place would be followed. */
    fun giveTo(entry: String, mode: Int?) {
        Os.chown(entry, uid, gid)
        // After the owner, whose change takes special bits away.
        mode?.let { Os.chmod(entry, it) }
        label?.let { Os.setxattr(entry, LABEL, it, 0) }
    }

    companion object {
        private const val LABEL = "security.selinux"

        /** That of the folder which the entry [at] lies in; null where the storage, or the shell, sees to it. */
        fun of(at: String): FolderOwner? {
            val folder = at.substringBeforeLast('/')
            if (Os.geteuid() != 0) return null
            val modes = modesIn(Os.readlink(folder)) ?: return null
            val stat = Os.stat(folder)
            return FolderOwner(folder, stat.st_uid, stat.st_gid, labelOf(folder), modes)
        }

        fun labelOf(entry: String): ByteArray? =
            try {
                Os.getxattr(entry, LABEL)
            } catch (_: ErrnoException) {
                null
            }

        /** Null in shared storage, which gives each file an owner and a mode of its own. */
        internal fun modesIn(folder: String): NewModes? =
            when {
                SHARED.any { "$folder/".startsWith(it) } -> null
                MODULES.any { "$folder/".startsWith(it) } -> PUBLIC
                "$folder/".startsWith("/data/") -> PRIVATE
                else -> PUBLIC
            }

        private val SHARED = listOf("/data/media/", "/storage/", "/mnt/")
        private val MODULES = listOf("/data/adb/modules/", "/data/adb/modules_update/")
    }
}
