package moe.shizuku.manager.files

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption

/** The files of the machine the test runs on, so that only the way to the phone's files is replaced. */
internal class TempFileStore : FileStore {
    override fun listRich(path: String, maxEntries: Int): PrivilegedFiles.RichListing {
        val children = File(path).listFiles() ?: throw FileNotFoundException(path)
        return PrivilegedFiles.RichListing(children.take(maxEntries).map(::entryOf), children.size > maxEntries)
    }

    override fun statRich(path: String): PrivilegedFiles.RichEntry? =
        File(path).takeIf { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }?.let(::entryOf)

    override fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End =
        TreeSearch.run(query, MachineTree, isWanted, isOffLimits = { false }) { folder, name ->
            onFound(FoundFile(folder, entryOf(File(folder, name))))
        }

    private object MachineTree : FileTree {
        override fun names(folder: String): List<String>? = File(folder).list()?.asList()

        override fun isFolder(path: String): Boolean = Files.isDirectory(File(path).toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    private fun entryOf(file: File): PrivilegedFiles.RichEntry {
        val link = Files.isSymbolicLink(file.toPath())
        val target = if (file.isDirectory) ModeBits.EntryKind.DIRECTORY else ModeBits.EntryKind.REGULAR_FILE
        return PrivilegedFiles.RichEntry(
            name = FsPath.fromDisplay(file.name),
            kind = if (link) ModeBits.EntryKind.SYMLINK else target,
            mode = 0b110_100_100,
            uid = 0,
            gid = 0,
            size = file.length(),
            modified = file.lastModified(),
            symlinkTarget = if (link) FsPath.fromDisplay(Files.readSymbolicLink(file.toPath()).toString()) else null,
            selinuxContext = null,
            targetKind = if (link) target else null,
        )
    }

    override fun exists(path: String): Boolean = File(path).exists()

    override fun mkdir(path: String) {
        if (!File(path).isDirectory && !File(path).mkdirs()) throw IOException("could not make $path")
    }

    override fun createFile(path: String) {
        if (!File(path).createNewFile()) throw IOException("$path is there")
    }

    override fun rename(from: String, to: String): Boolean = File(from).renameTo(File(to))

    override fun becomeLike(path: String, like: String) = Unit

    override fun delete(path: String, recursive: Boolean) {
        val done = if (recursive) File(path).deleteRecursively() else File(path).delete()
        if (!done) throw IOException("could not delete $path")
    }

    override fun chmod(path: String, mode: Int) = throw IOException("no modes here")

    override fun chown(path: String, uid: Int, gid: Int) = throw IOException("no owners here")

    override fun read(path: String): InputStream = File(path).inputStream()

    override fun write(path: String, isAdded: Boolean): OutputStream = FileOutputStream(path, isAdded)
}
