package moe.shizuku.manager.files

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The filesystem as file operations see it; a refusal is an [IOException]. */
@Suppress("TooManyFunctions") // One for each thing a filesystem does.
interface FileStore {
    @Throws(IOException::class)
    fun listRich(path: String, maxEntries: Int = PrivilegedFiles.DIR_ENTRIES_MAX): PrivilegedFiles.RichListing

    /** Null when nothing is there; it throws when that cannot be told. */
    @Throws(IOException::class) fun statRich(path: String): PrivilegedFiles.RichEntry?

    /** Blocks until the search ends; [onFound] gets each file as it is found. */
    @Throws(IOException::class)
    fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End

    /** A path that may not be looked at reads as absent. */
    @Throws(IOException::class) fun exists(path: String): Boolean

    @Throws(IOException::class) fun mkdir(path: String)

    @Throws(IOException::class) fun createFile(path: String)

    /** False when the two lie on different filesystems, or the system refuses. */
    @Throws(IOException::class) fun rename(from: String, to: String): Boolean

    /** Gives [path] the owner and the mode of [like], whose place it is about to take, where root has to see to it. */
    @Throws(IOException::class) fun becomeLike(path: String, like: String)

    @Throws(IOException::class) fun delete(path: String, recursive: Boolean = true)

    @Throws(IOException::class) fun chmod(path: String, mode: Int)

    @Throws(IOException::class) fun chown(path: String, uid: Int, gid: Int)

    @Throws(IOException::class) fun read(path: String): InputStream

    /** Unless it [isAdded] to its end, a file that is there is emptied. */
    @Throws(IOException::class) fun write(path: String, isAdded: Boolean = false): OutputStream
}
