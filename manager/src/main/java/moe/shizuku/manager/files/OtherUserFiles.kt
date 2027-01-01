package moe.shizuku.manager.files

import android.annotation.SuppressLint
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.util.UUID
import moe.shizuku.manager.users.UserId

private const val ANDROID = "Android"

/** Folders in [ANDROID]. */
private val CLOSED = setOf("data", "obb")

private const val REFUSED = "\"*:<>?\\|\u007F"

/** Whose storage the file service sees as `/sdcard`. */
internal val SHELL_USER = UserId(0)

/** A place in the shared storage of [user], by the names of the folders that lead to it. */
internal data class UserStoragePath(val user: UserId, val names: List<String>) {
    /** `primary:` and the names. */
    val documentId: String
        get() = "primary:" + names.joinToString("/")

    val folder: UserStoragePath?
        get() = if (names.isEmpty()) null else copy(names = names.dropLast(1))

    val isAndroid: Boolean
        get() = names.size == 1 && names[0].equals(ANDROID, ignoreCase = true)

    /** Whether it is, or is in, a folder whose files Android shows to nobody. */
    val isInClosed: Boolean
        get() = names.size > 1 && copy(names = names.take(1)).isAndroid && names[1].lowercase() in CLOSED

    /** Android would make it under another name: it changes a dot in front, and what a memory card cannot have. */
    val isRefused: Boolean
        get() = names.any { name -> name.startsWith('.') || name.any { it < ' ' || it in REFUSED } }

    fun beside(name: String): UserStoragePath = copy(names = names.dropLast(1) + name)

    companion object {
        private val SHARED = Regex("/storage/emulated/(\\d{1,9})(/.*)?", RegexOption.DOT_MATCHES_ALL)

        /** Null for a path that is not in any user's shared storage. */
        fun of(path: String): UserStoragePath? {
            val (id, inside) = SHARED.matchEntire(FsPath.normalize(path))?.destructured ?: return null
            return UserStoragePath(UserId(id.toInt()), inside.split('/').filter { it.isNotEmpty() })
        }

        @SuppressLint("SdCardPath") // The path that the user types, and not where this app keeps anything.
        private val OWN = listOf("/sdcard", "/storage/self/primary")

        private val STORAGE =
            Regex("/(?:storage/emulated|data/media|mnt/.+/emulated)/(\\d{1,9})(?:/.*)?", RegexOption.DOT_MATCHES_ALL)

        /** Whose shared storage [path] is in, under any of the names that it has. */
        fun ownerOf(path: String): UserId? {
            val normal = FsPath.normalize(path)
            // The server is the first user's, whoever asks it.
            if (OWN.any { normal == it || normal.startsWith("$it/") }) return SHELL_USER
            return STORAGE.matchEntire(normal)?.let { UserId(it.groupValues[1].toInt()) }
        }

        fun ofOther(path: String, self: UserId): UserStoragePath? = of(path)?.takeIf { it.user != self }
    }
}

/** What is known of one file. */
internal data class UserDocument(
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val modified: Long,
    /** Its app is still writing it, and Android opens it for no other. */
    val isUnfinished: Boolean = false,
)

/** The files of one user's shared storage, by [UserStoragePath.documentId]. */
internal interface UserDocuments {
    /** Null when nothing is there. */
    @Throws(IOException::class) fun find(id: String): UserDocument?

    @Throws(IOException::class) fun inside(id: String): List<UserDocument>

    /** The id of what was made: a name that is taken gets a number. */
    @Throws(IOException::class) fun make(folder: String, name: String, isFolder: Boolean): String

    /** The new id, which has a number when the name is taken. A folder stays in [folder]. */
    @Throws(IOException::class) fun rename(id: String, folder: String, name: String): String

    /** Without [recursive], a folder that has something in it stays, which is a failure. */
    @Throws(IOException::class) fun delete(id: String, recursive: Boolean)

    @Throws(IOException::class) fun open(id: String, mode: String): ParcelFileDescriptor
}

/**
 * The shared storage of other users, such as a work profile. Android keeps the shell out of its folders, but lets it
 * ask a provider of that user's for them.
 */
internal class OtherUserFiles(private val documentsOf: (UserId) -> UserDocuments) {
    fun stat(path: UserStoragePath): UserDocument? = documentsOf(path.user).find(path.documentId)

    fun list(path: UserStoragePath): List<UserDocument> {
        if (path.isInClosed) throw IOException("Android keeps ${path.names.joinToString("/")} to its apps")
        val documents = documentsOf(path.user)
        if (documents.find(path.documentId)?.isFolder != true) throw IOException("there is no such folder")
        val inside = documents.inside(path.documentId)
        if (!path.isAndroid) return inside
        // The provider leaves them out, and who moves the folder has to know of them.
        val listed = inside.mapTo(mutableSetOf()) { it.name }
        return inside + (CLOSED - listed).map { UserDocument(it, isFolder = true, 0, 0) }
    }

    fun makeFolder(path: UserStoragePath) {
        if (stat(path)?.isFolder == true) return
        path.folder?.let(::makeFolder)
        make(path, isFolder = true)
    }

    private fun requireTaken(path: UserStoragePath) {
        if (path.isRefused) throw IOException("Android takes no such name here: ${path.names.joinToString("/")}")
    }

    fun makeFile(path: UserStoragePath) = make(path, isFolder = false)

    private fun make(path: UserStoragePath, isFolder: Boolean) {
        requireTaken(path)
        val folder = path.folder ?: throw IOException("the storage of user ${path.user.value} is not there")
        val name = path.names.last()
        val documents = documentsOf(path.user)
        val made = documents.make(folder.documentId, name, isFolder)
        if (nameIn(made) != name) {
            documents.delete(made, recursive = false)
            throw IOException("$name is taken, or not a name that the storage allows")
        }
    }

    fun open(path: UserStoragePath, mode: Int): ParcelFileDescriptor {
        val isMade = mode and ParcelFileDescriptor.MODE_CREATE != 0
        if (isMade && stat(path) == null) makeFile(path)
        return documentsOf(path.user).open(path.documentId, modeName(mode))
    }

    fun delete(path: UserStoragePath, recursive: Boolean): Boolean {
        val documents = documentsOf(path.user)
        if (path.names.isEmpty()) return false
        val isFolder = documents.find(path.documentId)?.isFolder ?: return false
        if (isFolder && !recursive && list(path).isNotEmpty()) return false
        documents.delete(path.documentId, recursive)
        return true
    }

    /** False when it takes a copy, as from one user to another. */
    fun rename(from: UserStoragePath, to: UserStoragePath): Boolean {
        if (from.user != to.user || from.folder == null || to.folder == null) return false
        requireTaken(to)
        val documents = documentsOf(from.user)
        if (from.folder != to.folder && documents.find(from.documentId)?.isFolder != false) return false
        val old = documents.find(to.documentId)
        // The provider gives a taken name a number, so what is there goes aside first.
        val aside = to.beside("kirizuku-${UUID.randomUUID()}")
        return when {
            from == to -> true
            old == null -> documents.place(from, to)
            from.documentId.equals(to.documentId, ignoreCase = true) -> {
                documents.place(from, aside)
                documents.put(aside, to, orBackTo = from)
            }
            old.isFolder -> false
            else -> {
                documents.place(to, aside)
                documents.replace(from, to, aside)
            }
        }
    }

    /** Takes what waits at [aside] to [to], or else to [orBackTo]. */
    private fun UserDocuments.put(aside: UserStoragePath, to: UserStoragePath, orBackTo: UserStoragePath): Boolean =
        runCatching { place(aside, to) }
            .onFailure { failure ->
                if (runCatching { place(aside, orBackTo) }.isSuccess) throw failure
                throw IOException("${orBackTo.names.last()} is now called ${aside.names.last()}", failure)
            }
            .getOrThrow()

    /** What was at [to] waits at [aside]. */
    private fun UserDocuments.replace(from: UserStoragePath, to: UserStoragePath, aside: UserStoragePath): Boolean {
        val name = to.names.last()
        val hidden = aside.names.last()
        runCatching { place(from, to) }
            .onFailure { failure ->
                if (runCatching { place(aside, to) }.isSuccess) throw failure
                throw IOException("$name was not replaced, and is now called $hidden", failure)
            }
        if (runCatching { delete(aside.documentId, recursive = false) }.isFailure) {
            throw IOException("$name was replaced, but the old one could not be deleted: it is now called $hidden")
        }
        return true
    }

    private fun UserDocuments.place(from: UserStoragePath, to: UserStoragePath): Boolean {
        val name = to.names.last()
        val renamed = rename(from.documentId, checkNotNull(to.folder).documentId, name)
        if (nameIn(renamed) != name) {
            val made = to.beside(nameIn(renamed))
            val _ = rename(made.documentId, checkNotNull(from.folder).documentId, from.names.last())
            throw IOException("$name is taken, or not a name that the storage allows")
        }
        return true
    }

    private companion object {
        fun nameIn(id: String): String = id.substringAfter(':').substringAfterLast('/')

        fun modeName(mode: Int): String =
            when {
                mode and ParcelFileDescriptor.MODE_READ_WRITE == ParcelFileDescriptor.MODE_READ_ONLY -> "r"
                mode and ParcelFileDescriptor.MODE_APPEND != 0 -> "wa"
                mode and ParcelFileDescriptor.MODE_TRUNCATE != 0 -> "wt"
                else -> "rw"
            }
    }
}

/** The folders of one user as a search walks them: what it asks of a file was in the listing of its folder. */
internal class OtherUserTree(private val files: OtherUserFiles) : FileTree {
    private var listed: Map<String, UserDocument> = emptyMap()

    override fun names(folder: String): List<String>? {
        val path = UserStoragePath.of(folder) ?: return null
        val inside = runCatching { files.list(path) }.getOrNull() ?: return null
        listed = inside.associateBy { FsPath.join(folder, it.name) }
        return inside.map { it.name }
    }

    override fun isFolder(path: String): Boolean = listed[path]?.isFolder == true

    fun document(path: String): UserDocument? = listed[path]
}
