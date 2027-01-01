package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Unified filesystem facade: uses [PrivilegedFiles] (Shizuku shell syscalls) when Shizuku is running, and falls back
 * transparently to [LocalFilesBackend] (normal app access) otherwise. It keeps out of this app's own data, see
 * [PrivatePaths].
 */
object FilesBackend : FileStore {
    enum class Mode(val wire: String) {
        PRIVILEGED("privileged"),
        LOCAL("local"),
    }

    fun mode(): Mode = if (PrivilegedFiles.isAvailable()) Mode.PRIVILEGED else Mode.LOCAL

    @Throws(IOException::class)
    override fun listRich(path: String, maxEntries: Int): PrivilegedFiles.RichListing {
        PrivatePaths.requireOutside(path)
        return if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.listRich(path, maxEntries)
        } else {
            LocalFilesBackend.listRich(path, maxEntries)
        }
    }

    @Throws(IOException::class)
    override fun statRich(path: String): PrivilegedFiles.RichEntry? =
        if (runCatching { PrivatePaths.requireOutside(path) }.isFailure) {
            null
        } else if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.statRich(path)
        } else {
            LocalFilesBackend.statRich(path)
        }

    @Throws(IOException::class)
    override fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End {
        PrivatePaths.requireOutside(query.root)
        return if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.search(query, isWanted, onFound)
        } else {
            LocalFilesBackend.search(query, isWanted, onFound)
        }
    }

    @Throws(IOException::class)
    override fun exists(path: String): Boolean {
        PrivatePaths.requireOutside(path)
        return if (PrivilegedFiles.isAvailable()) PrivilegedFiles.exists(path) else LocalFilesBackend.exists(path)
    }

    @Throws(IOException::class)
    override fun mkdir(path: String) {
        PrivatePaths.requireOutside(path)
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.mkdir(path) else LocalFilesBackend.mkdir(path)
    }

    @Throws(IOException::class)
    override fun createFile(path: String) {
        PrivatePaths.requireOutside(path)
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.createFile(path) else LocalFilesBackend.createFile(path)
    }

    @Throws(IOException::class)
    override fun rename(from: String, to: String): Boolean {
        PrivatePaths.requireApart(from)
        PrivatePaths.requireOutside(to)
        return if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.rename(from, to)
        } else {
            LocalFilesBackend.rename(from, to)
        }
    }

    @Throws(IOException::class)
    override fun becomeLike(path: String, like: String) {
        PrivatePaths.requireOutside(path)
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.becomeLike(path, like)
    }

    @Throws(IOException::class)
    override fun delete(path: String, recursive: Boolean) {
        PrivatePaths.requireApart(path)
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.delete(path, recursive)
        } else {
            LocalFilesBackend.delete(path, recursive)
        }
    }

    @Throws(IOException::class)
    override fun chmod(path: String, mode: Int) {
        PrivatePaths.requireOutside(path)
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.chmod(path, mode) else LocalFilesBackend.chmod(path, mode)
    }

    @Throws(IOException::class)
    override fun chown(path: String, uid: Int, gid: Int) {
        PrivatePaths.requireOutside(path)
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.chown(path, uid, gid)
        } else {
            LocalFilesBackend.chown(path, uid, gid)
        }
    }

    override fun read(path: String): InputStream = ParcelFileDescriptor.AutoCloseInputStream(openRead(path))

    override fun write(path: String, isAdded: Boolean): OutputStream =
        ParcelFileDescriptor.AutoCloseOutputStream(openWrite(path, isAdded))

    @Throws(IOException::class)
    fun openRead(path: String): ParcelFileDescriptor {
        PrivatePaths.requireOutside(path)
        return if (PrivilegedFiles.isAvailable()) PrivilegedFiles.openRead(path) else LocalFilesBackend.openRead(path)
    }

    @Throws(IOException::class)
    fun openWrite(path: String, isAdded: Boolean): ParcelFileDescriptor {
        PrivatePaths.requireOutside(path)
        return if (PrivilegedFiles.isAvailable()) PrivilegedFiles.openWrite(path, isAdded)
        else LocalFilesBackend.openWrite(path, isAdded)
    }
}
