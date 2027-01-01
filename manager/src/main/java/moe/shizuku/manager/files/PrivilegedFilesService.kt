package moe.shizuku.manager.files

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Base64
import androidx.annotation.Keep
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.concurrent.thread
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.UserHandleCompat

/**
 * The other side of [IPrivilegedFiles], running in a process Shizuku started for this app.
 *
 * Nothing here is an Android component: Shizuku loads this class into an `app_process` of its own and calls it by name,
 * which is why it must stay public with a constructor it can find, and why the supplied [Context] is not kept - it is a
 * stub of one rather than a real application context, and framework calls made through it do not behave.
 *
 * What the class is for is the uid it runs under. With a server that ADB started it is the adb shell, so `File(path)`
 * here sees the directories the app cannot: `Android/data` and `Android/obb` (the shell has the supplementary group
 * they are opened to), `/system`, `/proc`, `/storage`. `/data/data` stays closed even here - the shell's SELinux domain
 * is denied on it - and nothing in this class pretends otherwise; a refusal comes back as the platform's own exception.
 *
 * With a server that runs as root it is root, except in the shell's own folders: an app that may use ADB but not root
 * can put a link there, and would have root write where it leads. Elsewhere root changes nothing through a link that
 * another app may have made, see [HeldPath], and never touches what [PrivatePaths] names, whoever asks.
 *
 * Read and write are both offered because an fd is an fd: the transport decides what may be opened, and the screens
 * that offer it decide what a person can reach.
 */
@Keep
class PrivilegedFilesService
internal constructor(
    private val shell: ShellIdentity,
    ownPackage: String,
    documentsOf: (UserId) -> UserDocuments,
) : IPrivilegedFiles.Stub() {

    /** The installed package, not the build's: Stealth mode renames it. */
    constructor(context: Context) : this(RealShell, context.packageName, { MediaDocuments(context, it) })

    private val others = OtherUserFiles(documentsOf)

    private fun ofOther(path: String): UserStoragePath? = UserStoragePath.ofOther(path, SHELL_USER)

    /** Null for a path that this process reaches by itself. */
    private fun <T : Any> withOther(path: String, work: OtherUserFiles.(UserStoragePath) -> T): T? =
        ofOther(path)?.let { answering(path) { others.work(it) } }

    private val private = PrivatePaths(ownPackage)

    private fun <T> reaching(vararg paths: String, work: () -> T): T = shell.reaching(*paths, work = work)

    /** A binder carries few exceptions to its caller, and this is one. */
    private fun <T> answering(path: String, work: () -> T): T =
        try {
            work()
        } catch (e: ErrnoException) {
            throw if (e.meansRefused) SecurityException("$path: ${e.message}", e)
            else IllegalStateException("$path: ${e.message}", e)
        } catch (e: IOException) {
            if ((e.cause as? ErrnoException)?.meansRefused == true) throw SecurityException(e.message, e)
            throw IllegalStateException(e.message ?: "$path cannot be reached", e)
        }

    private fun requireShared(path: String) {
        if (private.covers(path)) throw SecurityException("$path belongs to this app")
    }

    private fun <T> HeldPath.shared(work: (HeldPath) -> T): T = use {
        requireShared(it.real)
        work(it)
    }

    /** Does [work] on the entry [path] itself, link or not, in the folder that was looked at. */
    private fun <T> entry(path: String, isWhole: Boolean = false, work: (at: String) -> T): T {
        val name = File(path).name
        val parent = FsPath.parentOf(path)
        check(parent != null && name != "." && name != "..") { "$path names no entry of a folder" }
        return HeldPath.forChange(parent).shared { folder ->
            val real = FsPath.join(folder.real, name)
            requireShared(real)
            if (isWhole && private.liesAround(real)) throw SecurityException("$path holds the data of this app")
            work("${folder.at}/$name")
        }
    }

    override fun open(path: String, mode: Int): ParcelFileDescriptor =
        withOther(path) { open(it, mode) } ?: openOwn(path, mode)

    private fun openOwn(path: String, mode: Int): ParcelFileDescriptor =
        reaching(path) { answering(path) { if (mode.isReading) opened(path, mode) else openedForChange(path, mode) } }

    private val Int.isReading
        get() = this and ParcelFileDescriptor.MODE_READ_WRITE == ParcelFileDescriptor.MODE_READ_ONLY

    private fun opened(path: String, mode: Int) =
        HeldPath.following(path).shared { ParcelFileDescriptor.open(File(it.at), mode) }

    private fun openedForChange(path: String, mode: Int): ParcelFileDescriptor {
        val held =
            try {
                HeldPath.forChange(path)
            } catch (e: ErrnoException) {
                if (!e.meansAbsent || mode and ParcelFileDescriptor.MODE_CREATE == 0) throw e
                entry(path) { makeFile(it, OPENED_FILE_MODE) }
                HeldPath.forChange(path)
            }
        return held.shared {
            ParcelFileDescriptor.open(File(it.at), mode and ParcelFileDescriptor.MODE_CREATE.inv())
        }
    }

    /**
     * `sh -c`, with the two streams merged.
     *
     * Merged on purpose: the caller gets one string either way, and leaving stderr as a second stream it never reads is
     * how a command that writes more than a pipe's worth of errors deadlocks the service it is running in. A command
     * that fails says so by throwing, with its own output as the message, so the app does not show a failure as an
     * empty success.
     */
    override fun exec(command: String): String {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()

        val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val code = process.waitFor()
        if (code != 0) {
            throw IllegalStateException(output.trim().ifEmpty { "the command exited with $code" }.take(MAX_MESSAGE))
        }
        return output
    }

    /**
     * A directory, as records rather than as a shell listing.
     *
     * Parsing `ls` would be shorter and wrong: a name may contain anything including the spaces and newlines the
     * columns are separated by. Reading the directory in-process gives the names the filesystem actually holds, and the
     * escaping in [escape] keeps a name from forging a record of its own.
     */
    override fun list(path: String): ParcelFileDescriptor {
        withOther(path) { list(it) }
            ?.let { documents ->
                val sorted =
                    documents.sortedWith(
                        compareByDescending<UserDocument> { it.isFolder }.thenBy { it.name.lowercase() }
                    )
                return streamed(path, sorted.asSequence()) {
                    "${escape(it.name)}\t${if (it.isFolder) 'd' else 'f'}\t${if (it.isFolder) 0L else it.size}\t${it.modified}"
                }
            }
        // Directories first, then by name, so the screen and the service agree on the order and
        // the app is not sorting several hundred records it just paid a binder call for.
        val sorted =
            reaching(path) {
                val entries = namesIn(path).map { File(path, it) }
                entries.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            }

        return streamed(path, sorted.asSequence()) { entry ->
            val size = if (entry.isDirectory) 0L else runCatching { entry.length() }.getOrDefault(0L)
            escape(entry.name) +
                '\t' +
                (if (entry.isDirectory) 'd' else 'f') +
                '\t' +
                size +
                '\t' +
                entry.lastModified()
        }
    }

    override fun listRich(path: String, maxEntries: Int): ParcelFileDescriptor {
        val other = ofOther(path)
        if (other != null) {
            val documents = answering(path) { others.list(other) }
            return streamed(path, limited(documents, maxEntries) { formatDocument(it, other.user) }) { it }
        }
        val names = reaching(path) { namesIn(path) }
        val base = if (path.endsWith("/")) path else "$path/"
        return streamed(path, limited(names.asList(), maxEntries) { formatRichEntry(it, base + it) }) { it }
    }

    private fun <T> limited(entries: List<T>, max: Int, format: (T) -> String): Sequence<String> {
        val marker = if (entries.size > max) sequenceOf(TRUNCATED_MARKER) else emptySequence()
        return entries.asSequence().take(max).map(format) + marker
    }

    private fun namesIn(path: String): Array<String> =
        answering(path) {
            HeldPath.following(path).shared { File(it.at).list() } ?: error("cannot read the folder $path")
        }

    override fun search(root: String, text: String, showHidden: Boolean): ParcelFileDescriptor {
        val query = FileQuery(root, text, showHidden)
        val other = ofOther(root)
        if (other != null) {
            val tree = OtherUserTree(others)
            return searched(query, tree, { false }) { path, _ ->
                tree.document(path)?.let { formatDocument(it, other.user) }.orEmpty()
            }
        }
        val real = reaching(root) { answering(root) { HeldPath.following(root).shared { it.real } } }
        val isOffLimits = { path: String ->
            val own = FsPath.join(real, path.removePrefix(root).trimStart('/'))
            // The phone lets the shell into the storage of a clone user, and that one is asked for by itself.
            private.startsAt(own) || UserStoragePath.ownerOf(own).let { it != null && it != SHELL_USER }
        }
        return searched(query, DeviceTree, isOffLimits) { path, name -> formatRichEntry(name, path) }
    }

    private fun searched(
        query: FileQuery,
        tree: FileTree,
        isOffLimits: (String) -> Boolean,
        format: (path: String, name: String) -> String,
    ): ParcelFileDescriptor {
        return piped(query.root) { out ->
            var flushedAtNanos = System.nanoTime()
            val end =
                TreeSearch.run(
                    query,
                    tree,
                    // Only a write can tell that the reader went away.
                    isWanted = {
                        if (System.nanoTime() - flushedAtNanos >= SEARCH_FLUSH_NANOS) {
                            out.write("\n")
                            out.flush()
                            flushedAtNanos = System.nanoTime()
                        }
                        true
                    },
                    isOffLimits = isOffLimits,
                ) { folder, name ->
                    out.write(b64(folder.toByteArray(Charsets.UTF_8)))
                    out.write("\t")
                    out.write(format(FsPath.join(folder, name), name))
                    out.write("\n")
                }
            if (end == TreeSearch.End.LIMIT) out.write("$TRUNCATED_MARKER\n")
        }
    }

    private fun <T> streamed(path: String, items: Sequence<T>, line: (T) -> String): ParcelFileDescriptor =
        piped(path) { out ->
            for (item in items) {
                out.write(line(item))
                out.write("\n")
            }
        }

    /** Writes what is read at [path] on a thread of its own, because the pipe holds far less than a listing. */
    private fun piped(path: String, write: (BufferedWriter) -> Unit): ParcelFileDescriptor {
        val (reading, writing) = ParcelFileDescriptor.createReliablePipe()
        thread(name = "kiri-listing") {
            try {
                val out = FileOutputStream(writing.fileDescriptor).bufferedWriter()
                reaching(path) { write(out) }
                out.flush()
                writing.close()
            } catch (e: IOException) {
                // The reader went away, or learns of it from the pipe.
                val _ = runCatching { writing.closeWithError(e.message ?: "the listing broke off") }
            }
        }
        return reading
    }

    override fun statRich(path: String): String? {
        val other = ofOther(path) ?: return statOwn(path)
        return answering(path) { others.stat(other)?.let { formatDocument(it, other.user) } }
    }

    private fun statOwn(path: String): String? =
        try {
            requireShared(path)
            reaching(path) {
                FsPath.parentOf(path)?.let { parent ->
                    HeldPath.following(parent).use { requireShared(FsPath.join(it.real, File(path).name)) }
                }
                formatRichRecord(File(path).name.ifEmpty { path }, path, Os.lstat(path))
            }
        } catch (e: ErrnoException) {
            // One of the few exceptions that a binder carries to its caller.
            if (e.meansRefused) throw SecurityException("$path: ${e.message}", e)
            check(e.meansAbsent) { e.message ?: "$path cannot be read" }
            null
        }

    override fun createFile(path: String): Boolean {
        if (withOther(path) { makeFile(it) } != null) return true
        reaching(path) { answering(path) { entry(path) { makeFile(it, DEFAULT_FILE_MODE) } } }
        return true
    }

    override fun chmod(path: String, mode: Int): Boolean {
        requireOwn(path)
        reaching(path) {
            answering(path) { HeldPath.forChange(path).shared { Os.chmod(it.at, mode and MODE_BITS_MASK) } }
        }
        return true
    }

    override fun chown(path: String, uid: Int, gid: Int): Boolean {
        requireOwn(path)
        reaching(path) { answering(path) { entry(path) { Os.lchown(it, uid, gid) } } }
        return true
    }

    private fun requireOwn(path: String) {
        check(ofOther(path) == null) { "Android decides who owns the files of another user" }
    }

    /** The mode and the group are those that Android gives all shared storage. */
    private fun formatDocument(document: UserDocument, user: UserId): String {
        val (kind, mode) =
            when {
                document.isFolder -> KIND_DIRECTORY to SHARED_FOLDER_MODE
                document.isUnfinished -> KIND_UNKNOWN to 0
                else -> KIND_REGULAR to SHARED_FILE_MODE
            }
        val owner = user.value * UserHandleCompat.PER_USER_RANGE + MEDIA_RW
        val name = b64(document.name.toByteArray(Charsets.UTF_8))
        return "$name\t$kind\t$mode\t$owner\t$MEDIA_RW\t${document.size}\t${document.modified}\t\t\t"
    }

    private fun formatRichEntry(name: String, fullPath: String): String {
        val st = runCatching { Os.lstat(fullPath) }.getOrNull()
        if (st == null) {
            val nameB64 = b64(name.toByteArray(Charsets.UTF_8))
            return "$nameB64\t$KIND_UNKNOWN\t0\t0\t0\t0\t0\t\t\t"
        }
        return formatRichRecord(name, fullPath, st)
    }

    private fun formatRichRecord(name: String, fullPath: String, st: StructStat): String {
        val kind = kindFromMode(st.st_mode)
        val target =
            if (kind == KIND_SYMLINK) {
                runCatching { Os.readlink(fullPath) }.getOrDefault("")
            } else {
                ""
            }
        val targetKind =
            if (kind == KIND_SYMLINK) {
                runCatching { kindFromMode(Os.stat(fullPath).st_mode) }.getOrDefault("")
            } else {
                ""
            }
        val selinux =
            runCatching {
                    val raw = Os.getxattr(fullPath, SELINUX_XATTR)
                    raw?.let { bytes ->
                        val end = bytes.indexOf(0.toByte()).let { if (it >= 0) it else bytes.size }
                        bytes.copyOf(end)
                    }
                }
                .getOrNull()
        val mtimeMs = st.st_mtim.tv_sec * 1000L + st.st_mtim.tv_nsec / 1_000_000L
        val nameB64 = b64(name.toByteArray(Charsets.UTF_8))
        val targetB64 = if (target.isEmpty()) "" else b64(target.toByteArray(Charsets.UTF_8))
        val selinuxB64 = if (selinux == null || selinux.isEmpty()) "" else b64(selinux)
        return "$nameB64\t$kind\t${st.st_mode}\t${st.st_uid}\t${st.st_gid}\t${st.st_size}\t$mtimeMs\t$targetB64\t$selinuxB64\t$targetKind"
    }

    private fun kindFromMode(mode: Int): String =
        when {
            OsConstants.S_ISREG(mode) -> KIND_REGULAR
            OsConstants.S_ISDIR(mode) -> KIND_DIRECTORY
            OsConstants.S_ISLNK(mode) -> KIND_SYMLINK
            OsConstants.S_ISSOCK(mode) -> KIND_SOCKET
            OsConstants.S_ISFIFO(mode) -> KIND_FIFO
            OsConstants.S_ISBLK(mode) -> KIND_BLOCK
            OsConstants.S_ISCHR(mode) -> KIND_CHAR
            else -> KIND_UNKNOWN
        }

    override fun realPath(path: String): String? =
        if (ofOther(path) != null) FsPath.normalize(path) else realOwnPath(path)

    private fun realOwnPath(path: String): String? =
        try {
            reaching(path) { HeldPath.following(path).use { it.real } }
        } catch (_: ErrnoException) {
            null
        }

    override fun exists(path: String): Boolean =
        ofOther(path)?.let { runCatching { others.stat(it) != null }.getOrDefault(false) }
            ?: reaching(path) { File(path).exists() }

    override fun mkdir(path: String): Boolean {
        if (withOther(path) { makeFolder(it) } != null) return true
        reaching(path) { answering(path) { makeFolder(path) } }
        return true
    }

    private fun makeFolder(path: String) {
        if (File(path).isDirectory) return
        FsPath.parentOf(path)?.let(::makeFolder)
        entry(path) {
            Os.mkdir(it, NEW_FOLDER_MODE)
            val folder = FolderOwner.of(it) ?: return@entry
            // Held, as the folder's owner may have put another entry in its place.
            HeldPath.following(folder.at).use { parent ->
                parent.child(File(it).name).use { made ->
                    check(made.link == null) { "$path was replaced while it was made" }
                    folder.giveTo(made.at, folder.modes.folder)
                }
            }
        }
    }

    private fun makeFile(at: String, mode: Int) {
        val made = Os.open(at, NEW_FILE, mode)
        try {
            ParcelFileDescriptor.dup(made).use {
                val folder = FolderOwner.of(at) ?: return@use
                folder.giveTo("/proc/self/fd/${it.fd}", folder.modes.file)
            }
        } finally {
            Os.close(made)
        }
    }

    override fun becomeLike(path: String, like: String): Boolean = ofOther(path) == null && becomeLikeOwn(path, like)

    private fun becomeLikeOwn(path: String, like: String): Boolean =
        reaching(path, like) {
            answering(path) {
                entry(like) { model ->
                    val home = FolderOwner.of(model) ?: return@entry false
                    HeldPath.following(home.at).use { folder ->
                        folder.child(File(like).name).use { old ->
                            HeldPath.forChange(path).shared { new ->
                                old.link == null && copyOwner(old, new, home.modes)
                            }
                        }
                    }
                }
            }
        }

    private fun copyOwner(from: HeldPath, to: HeldPath, modes: NewModes): Boolean {
        val old = Os.stat(from.at)
        val isSameKind = OsConstants.S_ISDIR(old.st_mode) == OsConstants.S_ISDIR(Os.stat(to.at).st_mode)
        FolderOwner(from.at, old.st_uid, old.st_gid, FolderOwner.labelOf(from.at), modes)
            .giveTo(to.at, if (isSameKind) old.st_mode and MODE_BITS_MASK else null)
        return true
    }

    override fun rename(from: String, to: String): Boolean {
        val (oldOther, newOther) = ofOther(from) to ofOther(to)
        if (oldOther != null && newOther != null) return answering(from) { others.rename(oldOther, newOther) }
        // One is in another user's storage, and the other is not.
        if (oldOther != null || newOther != null) return false
        // Nobody gets to both: the shell not to the one, and root not to the other.
        if (leadsThroughShellFolder(from) != leadsThroughShellFolder(to)) return false
        return reaching(from, to) {
            answering(from) {
                entry(from, isWhole = true) { old -> entry(to) { new -> isOfOneOwner(old, new) && renamed(old, new) } }
            }
        }
    }

    /** A file that root moves keeps its owner, and the app whose folder it comes to could not open it. */
    private fun isOfOneOwner(from: String, to: String): Boolean {
        val (old, new) = FolderOwner.of(from) to FolderOwner.of(to)
        return old?.isSameAs(new) ?: (new == null)
    }

    /** False is an answer: what cannot be renamed to another filesystem is copied. */
    private fun renamed(from: String, to: String): Boolean = File(from).renameTo(File(to))

    /**
     * Deletes, deepest first.
     *
     * A directory only goes when it is empty, so the children have to be taken before it - and each one's own answer
     * matters, because a tree that could not be finished has to say so rather than report success over the part that
     * went.
     */
    override fun delete(path: String, recursive: Boolean): Boolean {
        withOther(path) { delete(it, recursive) }
            ?.let {
                return it
            }
        val name = File(path).name
        // Nothing holds the root folder.
        val parent = FsPath.parentOf(path) ?: return false
        if (!recursive) return reaching(path) { answering(path) { entry(path, isWhole = true) { File(it).delete() } } }
        // Closed by what was opened from it: each step below it is taken as whom its own path allows.
        val folder =
            reaching(path) {
                answering(path) {
                    entry(path, isWhole = true) {}
                    HeldPath.forChange(parent).shared {
                        // What the shell was led to stays the shell's, wherever it is.
                        DeviceFolder.of(it, if (leadsThroughShellFolder(path)) parent else it.real, shell)
                    }
                }
            }
        return folder.use { it.deleteTree(name) }
    }

    /**
     * Leaves the process.
     *
     * Unbinding the service only drops the connection to it; the process keeps running until it is told to stop, which
     * is what this is for.
     */
    override fun destroy() {
        System.exit(0)
    }

    override fun uid(): Int = Os.getuid()

    private companion object {
        /** Well under the binder's reply limit, so a long error cannot fail the call itself. */
        const val MAX_MESSAGE = 16 * 1024
        const val DEFAULT_FILE_MODE = 420 // 0644
        /** What [ParcelFileDescriptor.open] gives a file that it makes. */
        const val OPENED_FILE_MODE = 504 // 0770
        const val NEW_FOLDER_MODE = 511 // 0777
        const val MODE_BITS_MASK = 4095 // 07777
        const val SHARED_FILE_MODE = 33_200 // 0100660
        const val SHARED_FOLDER_MODE = 17_912 // 042770
        /** Android's id for the group that the shared storage belongs to. */
        const val MEDIA_RW = 1023
        const val SELINUX_XATTR = "security.selinux"
        const val TRUNCATED_MARKER = "#TRUNCATED"

        /** A search shows what it has this often. */
        const val SEARCH_FLUSH_NANOS = 100_000_000L

        /** Never a file that is there, nor one that a link leads to. */
        val NEW_FILE = OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY

        const val KIND_REGULAR = "regular_file"
        const val KIND_DIRECTORY = "directory"
        const val KIND_SYMLINK = "symlink"
        const val KIND_SOCKET = "socket"
        const val KIND_FIFO = "fifo"
        const val KIND_BLOCK = "block_device"
        const val KIND_CHAR = "char_device"
        const val KIND_UNKNOWN = "unknown"

        /** Backslash first, or the escapes added for tab and newline would be escaped again. */
        fun escape(name: String): String = name.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

        fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}
