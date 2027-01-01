package moe.shizuku.manager.files

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Base64
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.FilesEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.WithoutRoot
import rikka.shizuku.Shizuku
import rikka.shizuku.UserServices
import rikka.shizuku.protocol.UserServiceId
import rikka.shizuku.protocol.UserServiceOptions

/**
 * Files as the shell, through a Shizuku user service that hands back real [ParcelFileDescriptor]s. Bound once, rebound
 * after a death. Blocking: call off the main thread. Refusals arrive as [IOException].
 */
object PrivilegedFiles {

    /** Fixed: a later build finds and replaces the service an earlier one started by this tag. */
    private const val SERVICE_TAG = "shizuku-next-files"
    private const val PROCESS_SUFFIX = "files"

    private const val BIND_TIMEOUT_SECONDS = 10L
    private const val ROOT_UID = 0

    /** Name, kind, size and modification time. */
    private const val LISTING_FIELDS = 4
    private const val RICH_FIELDS = 10
    const val DIR_ENTRIES_MAX = 100_000
    private const val TRUNCATED_MARKER = "#TRUNCATED"

    data class Entry(
        val name: String,
        val directory: Boolean,
        val size: Long,
        val modified: Long,
    )

    data class RichEntry(
        val name: FsPath.RawPath,
        val kind: ModeBits.EntryKind,
        val mode: Int,
        val uid: Int,
        val gid: Int,
        val size: Long,
        val modified: Long,
        val symlinkTarget: FsPath.RawPath?,
        val selinuxContext: String?,
        /** What a symlink leads to, or null for anything else and for a broken one. */
        val targetKind: ModeBits.EntryKind? = null,
    ) {
        /** Whether opening it shows a folder. */
        val opensAsDirectory: Boolean
            get() = (targetKind ?: kind) == ModeBits.EntryKind.DIRECTORY
    }

    data class RichListing(
        val entries: List<RichEntry>,
        val truncated: Boolean,
    )

    private val args by lazy {
        UserServiceOptions(
            id =
                UserServiceId(
                    // The installed package, not the build's: Stealth mode renames it.
                    ComponentName(
                        ShizukuApplication.appContext.packageName,
                        PrivilegedFilesService::class.java.name,
                    ),
                    SERVICE_TAG,
                ),
            processNameSuffix = PROCESS_SUFFIX,
            versionCode = BuildConfig.VERSION_CODE,
            debuggable = BuildConfig.DEBUG,
            lifetime = WhileBound,
        )
    }

    private val connection = Connection()

    /** No permission check: the server allows the manager by package name regardless. */
    fun isAvailable(): Boolean = ShizukuStateMachine.isRunning()

    @Throws(IOException::class) fun list(path: String): List<Entry> = parse(lines(call { it.list(path) }))

    @Throws(IOException::class)
    fun listRich(path: String, maxEntries: Int = DIR_ENTRIES_MAX): RichListing =
        parseRich(lines(call { it.listRich(path, maxEntries.coerceIn(1, DIR_ENTRIES_MAX)) }))

    /** At its end the stream asks the pipe by itself whether the service broke off before it, and throws. */
    private fun lines(listing: ParcelFileDescriptor): List<String> =
        ParcelFileDescriptor.AutoCloseInputStream(listing).bufferedReader().use { it.readLines() }

    @Throws(IOException::class) fun realPath(path: String): String? = call { it.realPath(path) }

    @Throws(IOException::class)
    fun statRich(path: String): RichEntry? = call { it.statRich(path) }?.let(::parseRichLine)

    @Throws(IOException::class)
    fun search(query: FileQuery, isWanted: () -> Boolean, onFound: (FoundFile) -> Unit): TreeSearch.End {
        val stream = call { it.search(query.root, query.text, query.showHidden) }
        return ParcelFileDescriptor.AutoCloseInputStream(stream).bufferedReader().use { reader ->
            generateSequence { reader.readLine() }
                .firstNotNullOfOrNull { line ->
                    when {
                        !isWanted() -> TreeSearch.End.UNWANTED
                        line == TRUNCATED_MARKER -> TreeSearch.End.LIMIT
                        else -> {
                            parseFound(line)?.let(onFound)
                            null
                        }
                    }
                } ?: TreeSearch.End.WHOLE_TREE
        }
    }

    @Throws(IOException::class)
    fun createFile(path: String) {
        if (!call { it.createFile(path) }) throw IOException("cannot create file $path")
    }

    @Throws(IOException::class)
    fun chmod(path: String, mode: Int) {
        if (!call { it.chmod(path, mode) }) throw IOException("cannot chmod $path")
    }

    @Throws(IOException::class)
    fun chown(path: String, uid: Int, gid: Int) {
        if (!call { it.chown(path, uid, gid) }) throw IOException("cannot chown $path")
    }

    @Throws(IOException::class) fun exec(command: String): String = call { it.exec(command) }

    /** A path that may not be looked at reads as absent; a service that does not answer throws. */
    @Throws(IOException::class) fun exists(path: String): Boolean = call { it.exists(path) }

    @Throws(IOException::class)
    fun mkdir(path: String) {
        if (!call { it.mkdir(path) }) throw IOException("cannot create $path")
    }

    /** False means the caller has to copy instead. */
    @Throws(IOException::class) fun rename(from: String, to: String): Boolean = call { it.rename(from, to) }

    @Throws(IOException::class)
    fun becomeLike(path: String, like: String) {
        val _ = call { it.becomeLike(path, like) }
    }

    @Throws(IOException::class)
    fun delete(path: String, recursive: Boolean = true) {
        if (!call { it.delete(path, recursive) }) throw IOException("cannot remove $path")
    }

    @Throws(IOException::class)
    fun openWrite(path: String, isAdded: Boolean = false): ParcelFileDescriptor {
        File(path).parent?.let { parent ->
            if (!exists(parent)) {
                val _ = runCatching { mkdir(parent) }
            }
        }
        return open(
            path,
            ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                (if (isAdded) ParcelFileDescriptor.MODE_APPEND else ParcelFileDescriptor.MODE_TRUNCATE),
        )
    }

    @Throws(IOException::class)
    private fun open(path: String, mode: Int): ParcelFileDescriptor =
        call { it.open(path, mode) } ?: throw IOException("no descriptor for $path")

    @Throws(IOException::class)
    fun openRead(path: String): ParcelFileDescriptor = open(path, ParcelFileDescriptor.MODE_READ_ONLY)

    private fun <T> call(call: (IPrivilegedFiles) -> T): T {
        val connected = connected()
        return try {
            // Asked of the process that does it: the server may be another one than the call was allowed for.
            if (WithoutRoot.holds && connected.uid() == ROOT_UID) {
                throw IOException("Shizuku runs as root since this was allowed")
            }
            call(connected)
        } catch (e: RemoteException) {
            // Not retried: the command may already have run.
            connection.drop(connected.asBinder())
            throw IOException("the privileged file service disconnected", e)
        } catch (e: SecurityException) {
            throw AccessDeniedException(null, null, e.message).apply { initCause(e) }
        } catch (e: IllegalStateException) {
            throw IOException(e.message ?: "the privileged file service refused", e)
        }
    }

    private fun connected(): IPrivilegedFiles {
        val service = connection.alive() ?: if (isAvailable()) connection.connect(args) else null
        return service ?: throw IOException("the privileged file service is not running")
    }

    private class PendingBind(val latch: CountDownLatch, val starts: Boolean)

    private class Connection : ServiceConnection {
        private val lock = Any()
        private var service: IPrivilegedFiles? = null
        private var binder: IBinder? = null
        private var deathRecipient: IBinder.DeathRecipient? = null

        private var binding: CountDownLatch? = null

        /** Who [service] was asked of: its process outlives that server for a moment, and may have more power. */
        private var server: IBinder? = null

        fun alive(): IPrivilegedFiles? =
            synchronized(lock) { service?.takeIf { it.asBinder().isBinderAlive && server === Shizuku.binder } }

        fun connect(options: UserServiceOptions): IPrivilegedFiles? {
            val pending =
                synchronized(lock) {
                    if (alive() != null) {
                        null
                    } else {
                        binding?.let { PendingBind(it, starts = false) }
                            ?: PendingBind(CountDownLatch(1).also { binding = it }, starts = true).also {
                                server = Shizuku.binder
                            }
                    }
                } ?: return alive()

            if (pending.starts) {
                runCatching { UserServices.bind(options, this) }
                    .onFailure {
                        Log.event(FilesEvent(BIND_FAILED, ErrorClass.of(it)))
                        complete(pending.latch)
                    }
            }

            // Callbacks arrive on the main looper, so waiting there would deadlock.
            return if (Looper.myLooper() == Looper.getMainLooper()) alive() else await(pending.latch)
        }

        private fun await(latch: CountDownLatch): IPrivilegedFiles? {
            val connected = runCatching { latch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!connected) {
                Log.event(FilesEvent(BIND_TIMEOUT))
                complete(latch)
            }
            return alive()
        }

        override fun onServiceConnected(name: ComponentName, newBinder: IBinder) {
            val connected = IPrivilegedFiles.Stub.asInterface(newBinder)
            val recipient = IBinder.DeathRecipient { drop(newBinder) }
            if (runCatching { newBinder.linkToDeath(recipient, 0) }.isFailure) {
                complete(null)
                return
            }

            val latch =
                synchronized(lock) {
                    val previousBinder = binder
                    val previousRecipient = deathRecipient
                    binder = newBinder
                    deathRecipient = recipient
                    service = connected
                    val pending = binding
                    binding = null
                    if (previousBinder != null && previousRecipient != null && previousBinder !== newBinder) {
                        val _ = runCatching { previousBinder.unlinkToDeath(previousRecipient, 0) }
                    }
                    pending
                }
            latch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) = drop(null)

        override fun onBindingDied(name: ComponentName) = drop(null)

        override fun onNullBinding(name: ComponentName) = drop(null)

        private fun complete(expected: CountDownLatch?) {
            val latch =
                synchronized(lock) {
                    if (expected != null && binding !== expected) return
                    val pending = binding
                    binding = null
                    pending
                }
            latch?.countDown()
        }

        /** [expected] null drops whichever is bound. */
        fun drop(expected: IBinder?) {
            val held: IBinder?
            val recipient: IBinder.DeathRecipient?
            val latch: CountDownLatch?
            synchronized(lock) {
                if (expected != null && binder !== expected) return
                held = binder
                recipient = deathRecipient
                service = null
                binder = null
                deathRecipient = null
                latch = binding
                binding = null
            }
            if (held != null && recipient != null) {
                val _ = runCatching { held.unlinkToDeath(recipient, 0) }
            }
            latch?.countDown()
        }
    }

    private fun parseRich(lines: List<String>): RichListing =
        RichListing(entries = lines.mapNotNull(::parseRichLine), truncated = lines.lastOrNull() == TRUNCATED_MARKER)

    /** Null for the empty line of a search that has found nothing for a while. */
    private fun parseFound(line: String): FoundFile? {
        val folder =
            runCatching { Base64.decode(line.substringBefore('\t'), Base64.NO_WRAP) }.getOrNull() ?: return null
        return parseRichLine(line.substringAfter('\t'))?.let { FoundFile(folder.toString(Charsets.UTF_8), it) }
    }

    private fun parseRichLine(line: String): RichEntry? {
        val fields = line.split('\t', limit = RICH_FIELDS)
        if (fields.size != RICH_FIELDS) return null
        val nameBytes = runCatching { Base64.decode(fields[0], Base64.NO_WRAP) }.getOrNull() ?: return null
        val kind = ModeBits.EntryKind.fromWire(fields[1])
        val mode = fields[2].toIntOrNull() ?: 0
        val uid = fields[3].toIntOrNull() ?: 0
        val gid = fields[4].toIntOrNull() ?: 0
        val size = fields[5].toLongOrNull() ?: 0L
        val modified = fields[6].toLongOrNull() ?: 0L
        val targetBytes =
            if (fields[7].isEmpty()) {
                null
            } else {
                runCatching { Base64.decode(fields[7], Base64.NO_WRAP) }.getOrNull()
            }
        val selinux =
            if (fields[8].isEmpty()) {
                null
            } else {
                runCatching { String(Base64.decode(fields[8], Base64.NO_WRAP), Charsets.UTF_8) }.getOrNull()
            }
        return RichEntry(
            name = FsPath.fromBytes(nameBytes),
            kind = kind,
            mode = mode,
            uid = uid,
            gid = gid,
            size = size,
            modified = modified,
            symlinkTarget = targetBytes?.let(FsPath::fromBytes),
            selinuxContext = selinux?.ifEmpty { null },
            targetKind = fields[9].takeIf { it.isNotEmpty() }?.let(ModeBits.EntryKind::fromWire),
        )
    }

    private fun parse(lines: List<String>): List<Entry> = lines.mapNotNull { line ->
        val fields = line.split('\t', limit = LISTING_FIELDS)
        if (fields.size != LISTING_FIELDS) return@mapNotNull null
        val size = fields[2].toLongOrNull() ?: return@mapNotNull null
        val modified = fields[3].toLongOrNull() ?: return@mapNotNull null
        Entry(
            name = unescape(fields[0]),
            directory = fields[1] == "d",
            size = size,
            modified = modified,
        )
    }

    private fun unescape(name: String): String {
        val out = StringBuilder(name.length)
        var index = 0
        while (index < name.length) {
            val character = name[index]
            if (character != '\\' || index == name.length - 1) {
                out.append(character)
                index++
                continue
            }
            when (val escaped = name[index + 1]) {
                '\\' -> out.append('\\')
                't' -> out.append('\t')
                'n' -> out.append('\n')
                else -> out.append(escaped)
            }
            index += 2
        }
        return out.toString()
    }
}
