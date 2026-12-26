package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import java.io.IOException

/**
 * Unified filesystem facade: uses [PrivilegedFiles] (Shizuku shell syscalls) when Shizuku is
 * running, and falls back transparently to [LocalFilesBackend] (normal app access) otherwise.
 */
object FilesBackend {
    enum class Mode(val wire: String) {
        PRIVILEGED("privileged"),
        LOCAL("local"),
    }

    fun mode(): Mode = if (PrivilegedFiles.isAvailable()) Mode.PRIVILEGED else Mode.LOCAL

    @Throws(IOException::class)
    fun listRich(path: String, maxEntries: Int = PrivilegedFiles.DIR_ENTRIES_MAX): PrivilegedFiles.RichListing =
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.listRich(path, maxEntries)
        } else {
            LocalFilesBackend.listRich(path, maxEntries)
        }

    fun statRich(path: String): PrivilegedFiles.RichEntry? =
        if (PrivilegedFiles.isAvailable()) {
            runCatching { PrivilegedFiles.statRich(path) }.getOrNull()
        } else {
            LocalFilesBackend.statRich(path)
        }

    fun exists(path: String): Boolean =
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.exists(path)
        } else {
            LocalFilesBackend.exists(path)
        }

    @Throws(IOException::class)
    fun mkdir(path: String) {
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.mkdir(path) else LocalFilesBackend.mkdir(path)
    }

    @Throws(IOException::class)
    fun createFile(path: String) {
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.createFile(path) else LocalFilesBackend.createFile(path)
    }

    @Throws(IOException::class)
    fun rename(from: String, to: String): Boolean =
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.rename(from, to) else LocalFilesBackend.rename(from, to)

    @Throws(IOException::class)
    fun delete(path: String, recursive: Boolean = true) {
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.delete(path, recursive)
        } else {
            LocalFilesBackend.delete(path, recursive)
        }
    }

    @Throws(IOException::class)
    fun chmod(path: String, mode: Int) {
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.chmod(path, mode) else LocalFilesBackend.chmod(path, mode)
    }

    @Throws(IOException::class)
    fun chown(path: String, uid: Int, gid: Int) {
        if (PrivilegedFiles.isAvailable()) {
            PrivilegedFiles.chown(path, uid, gid)
        } else {
            LocalFilesBackend.chown(path, uid, gid)
        }
    }

    @Throws(IOException::class)
    fun openRead(path: String): ParcelFileDescriptor =
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.openRead(path) else LocalFilesBackend.openRead(path)

    @Throws(IOException::class)
    fun openWrite(path: String): ParcelFileDescriptor =
        if (PrivilegedFiles.isAvailable()) PrivilegedFiles.openWrite(path) else LocalFilesBackend.openWrite(path)
}
