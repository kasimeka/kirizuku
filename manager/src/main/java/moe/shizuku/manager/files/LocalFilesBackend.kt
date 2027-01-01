package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.IOException

internal val ErrnoException.meansRefused: Boolean
    get() = errno == OsConstants.EACCES || errno == OsConstants.EPERM

internal val ErrnoException.meansAbsent: Boolean
    get() = errno == OsConstants.ENOENT || errno == OsConstants.ENOTDIR

/**
 * Unprivileged in-process filesystem backend used when Shizuku is stopped or ungranted. Mirrors [PrivilegedFiles] so
 * the file manager stays usable on normal accessible storage.
 */
object LocalFilesBackend {
    private const val DEFAULT_FILE_MODE = 420 // 0644
    private const val MODE_BITS_MASK = 4095 // 07777
    private const val SELINUX_XATTR = "security.selinux"

    @Throws(IOException::class)
    fun listRich(path: String, maxEntries: Int = PrivilegedFiles.DIR_ENTRIES_MAX): PrivilegedFiles.RichListing {
        val dir = File(path)
        val names = dir.list() ?: throw IOException("Cannot read directory: $path")
        val cap = maxEntries.coerceIn(1, PrivilegedFiles.DIR_ENTRIES_MAX)
        val truncated = names.size > cap
        val limit = minOf(names.size, cap)
        val base = if (path.endsWith("/")) path else "$path/"
        val entries = ArrayList<PrivilegedFiles.RichEntry>(limit)
        for (i in 0 until limit) {
            val name = names[i]
            val fullPath = base + name
            entries.add(statInternal(name, fullPath))
        }
        return PrivilegedFiles.RichListing(entries, truncated = truncated)
    }

    @Throws(IOException::class)
    fun statRich(path: String): PrivilegedFiles.RichEntry? =
        try {
            val _ = Os.lstat(path)
            statInternal(File(path).name.ifEmpty { path }, path)
        } catch (e: ErrnoException) {
            if (!e.meansAbsent) throw IOException(e.message, e)
            null
        }

    @Throws(IOException::class)
    fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End =
        TreeSearch.run(query, DeviceTree, isWanted, PrivatePaths::isOwnRoot) { folder, name ->
            onFound(FoundFile(folder, statInternal(name, FsPath.join(folder, name))))
        }

    fun exists(path: String): Boolean = File(path).exists()

    @Throws(IOException::class)
    fun mkdir(path: String) {
        val file = File(path)
        if (!file.isDirectory && !file.mkdirs()) throw IOException("cannot create $path")
    }

    @Throws(IOException::class)
    fun createFile(path: String) {
        runCatching {
                val fd =
                    Os.open(path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY, DEFAULT_FILE_MODE)
                Os.close(fd)
            }
            .onFailure { err ->
                throw IOException(err.message ?: "cannot create file $path", err)
            }
    }

    fun rename(from: String, to: String): Boolean = File(from).renameTo(File(to))

    @Throws(IOException::class)
    fun delete(path: String, recursive: Boolean = true) {
        if (!deleteRecursive(File(path), recursive)) throw IOException("cannot remove $path")
    }

    @Throws(IOException::class)
    fun chmod(path: String, mode: Int) {
        runCatching { Os.chmod(path, mode and MODE_BITS_MASK) }
            .onFailure { err -> throw IOException(err.message ?: "cannot chmod $path", err) }
    }

    @Throws(IOException::class)
    fun chown(path: String, uid: Int, gid: Int) {
        runCatching { Os.lchown(path, uid, gid) }
            .onFailure { err -> throw IOException(err.message ?: "cannot chown $path", err) }
    }

    @Throws(IOException::class)
    fun openRead(path: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)

    @Throws(IOException::class)
    fun openWrite(path: String, isAdded: Boolean): ParcelFileDescriptor {
        File(path).parentFile?.let { parent ->
            if (!parent.exists()) {
                val _ = parent.mkdirs()
            }
        }
        return ParcelFileDescriptor.open(
            File(path),
            ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                (if (isAdded) ParcelFileDescriptor.MODE_APPEND else ParcelFileDescriptor.MODE_TRUNCATE),
        )
    }

    private fun deleteRecursive(file: File, recursive: Boolean): Boolean {
        // As in PrivilegedFilesService.delete: a link goes, what it points to stays.
        val mode = runCatching { Os.lstat(file.path).st_mode }.getOrNull() ?: return false
        val childrenGone =
            !OsConstants.S_ISDIR(mode) || !recursive || file.listFiles()?.all { deleteRecursive(it, true) } ?: true
        return childrenGone && file.delete()
    }

    private fun statInternal(name: String, fullPath: String): PrivilegedFiles.RichEntry {
        val st: StructStat? = runCatching { Os.lstat(fullPath) }.getOrNull()
        val rawName = FsPath.fromDisplay(name)
        if (st == null) {
            val f = File(fullPath)
            val kind = if (f.isDirectory) ModeBits.EntryKind.DIRECTORY else ModeBits.EntryKind.REGULAR_FILE
            return PrivilegedFiles.RichEntry(
                name = rawName,
                kind = kind,
                mode = if (f.isDirectory) 0x41ED else 0x81A4,
                uid = 0,
                gid = 0,
                size = if (f.isDirectory) 0L else f.length(),
                modified = f.lastModified(),
                symlinkTarget = null,
                selinuxContext = null,
            )
        }
        val kind = ModeBits.kindOf(st.st_mode)
        val target =
            if (kind == ModeBits.EntryKind.SYMLINK) {
                runCatching { Os.readlink(fullPath) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let(FsPath::fromDisplay)
            } else {
                null
            }
        val selinux =
            runCatching {
                    Os.getxattr(fullPath, SELINUX_XATTR)?.let { bytes ->
                        val end = bytes.indexOf(0.toByte()).let { if (it >= 0) it else bytes.size }
                        String(bytes, 0, end, Charsets.UTF_8).ifEmpty { null }
                    }
                }
                .getOrNull()
        val mtimeMs = st.st_mtim.tv_sec * 1000L + st.st_mtim.tv_nsec / 1_000_000L
        return PrivilegedFiles.RichEntry(
            name = rawName,
            kind = kind,
            mode = st.st_mode,
            uid = st.st_uid,
            gid = st.st_gid,
            size = st.st_size,
            modified = mtimeMs,
            symlinkTarget = target,
            selinuxContext = selinux,
            targetKind =
                if (kind == ModeBits.EntryKind.SYMLINK) {
                    runCatching { ModeBits.kindOf(Os.stat(fullPath).st_mode) }.getOrNull()
                } else {
                    null
                },
        )
    }
}
