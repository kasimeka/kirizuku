package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File

/**
 * A folder that stays the same one, whatever takes its place on its path: root deletes in folders that an app owns, and
 * the app could put a link there between two steps.
 */
internal interface OpenFolder : Closeable {
    /** Null when it cannot be read. */
    fun names(): List<String>?

    /** Null for what is no folder, as a link to one is not, and for one that cannot be opened. */
    fun open(name: String): OpenFolder?

    /** Whether it went, as a folder does only when it is empty. */
    fun remove(name: String): Boolean
}

/** Deletes [name] in this folder, deepest first, and tells whether all of it went. */
internal fun OpenFolder.deleteTree(name: String): Boolean {
    val isEmpty = open(name)?.use { folder -> folder.names().orEmpty().all { folder.deleteTree(it) } } ?: true
    return isEmpty && remove(name)
}

/** What is done here is done as whom the path allows, see [reaching]. */
internal class DeviceFolder
private constructor(
    private val opened: ParcelFileDescriptor,
    private val path: String,
    private val shell: ShellIdentity,
) : OpenFolder {
    private val here = "/proc/self/fd/${opened.fd}"

    private fun pathOf(name: String) = "${path.trimEnd('/')}/$name"

    override fun names(): List<String>? = shell.reaching(path) { File(here).list()?.asList() }

    override fun open(name: String): OpenFolder? =
        shell.reaching(pathOf(name)) {
            try {
                val entry = "$here/$name"
                // Opened only when it is a folder, as opening a device can have it do something.
                if (OsConstants.S_ISDIR(Os.lstat(entry).st_mode)) {
                    DeviceFolder(opened(entry, OsConstants.O_NOFOLLOW), pathOf(name), shell)
                } else {
                    null
                }
            } catch (_: ErrnoException) {
                null
            }
        }

    override fun remove(name: String): Boolean = shell.reaching(pathOf(name)) { File(here, name).delete() }

    override fun close() = opened.close()

    companion object {
        /** Null when there is no such folder or it cannot be opened. */
        fun at(path: String, shell: ShellIdentity): DeviceFolder? =
            shell.reaching(path) {
                try {
                    DeviceFolder(opened(path, 0), path, shell)
                } catch (_: ErrnoException) {
                    null
                }
            }

        fun opened(path: String, flags: Int): ParcelFileDescriptor {
            val folder =
                Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC or flags, 0)
            return try {
                // The one way to the number of a descriptor.
                ParcelFileDescriptor.dup(folder)
            } finally {
                Os.close(folder)
            }
        }
    }
}
