package moe.shizuku.manager.files

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.FilesEvent
import moe.shizuku.manager.log.FilesWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.UserServices
import rikka.shizuku.protocol.UserServiceId
import rikka.shizuku.protocol.UserServiceLifetime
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

    /** Name, kind, size and modification time. */
    private const val LISTING_FIELDS = 4

    data class Entry(
        val name: String,
        val directory: Boolean,
        val size: Long,
        val modified: Long,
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
            lifetime = UserServiceLifetime.WhileBound,
        )
    }

    private val connection = Connection()

    /** No permission check: the server allows the manager by package name regardless. */
    fun isAvailable(): Boolean = ShizukuStateMachine.isRunning()

    @Throws(IOException::class) fun list(path: String): List<Entry> = call { it.list(path) }.let(::parse)

    @Throws(IOException::class) fun exec(command: String): String = call { it.exec(command) }

    /** An unreadable path reads as absent. */
    fun exists(path: String): Boolean = runCatching { call { it.exists(path) } }.getOrDefault(false)

    @Throws(IOException::class)
    fun mkdir(path: String) {
        if (!call { it.mkdir(path) }) throw IOException("cannot create $path")
    }

    /** False means the caller has to copy instead. */
    @Throws(IOException::class) fun rename(from: String, to: String): Boolean = call { it.rename(from, to) }

    @Throws(IOException::class)
    fun delete(path: String, recursive: Boolean = true) {
        if (!call { it.delete(path, recursive) }) throw IOException("cannot remove $path")
    }

    @Throws(IOException::class)
    fun openWrite(path: String): ParcelFileDescriptor {
        File(path).parent?.let { parent ->
            if (!exists(parent)) {
                val _ = runCatching { mkdir(parent) }
            }
        }
        return open(
            path,
            ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE,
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
            call(connected)
        } catch (e: RemoteException) {
            // Not retried: the command may already have run.
            connection.drop(connected.asBinder())
            throw IOException("the privileged file service disconnected", e)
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

        fun alive(): IPrivilegedFiles? = service?.takeIf { it.asBinder().isBinderAlive }

        fun connect(options: UserServiceOptions): IPrivilegedFiles? {
            val pending =
                synchronized(lock) {
                    if (alive() != null) {
                        null
                    } else {
                        binding?.let { PendingBind(it, starts = false) }
                            ?: PendingBind(CountDownLatch(1).also { binding = it }, starts = true)
                    }
                } ?: return alive()

            if (pending.starts) {
                runCatching { UserServices.bind(options, this) }
                    .onFailure {
                        Log.event(FilesEvent(FilesWhat.BIND_FAILED, ErrorClass.of(it)))
                        complete(pending.latch)
                    }
            }

            // Callbacks arrive on the main looper, so waiting there would deadlock.
            return if (Looper.myLooper() == Looper.getMainLooper()) service else await(pending.latch)
        }

        private fun await(latch: CountDownLatch): IPrivilegedFiles? {
            val connected = runCatching { latch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!connected) {
                Log.event(FilesEvent(FilesWhat.BIND_TIMEOUT))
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

    private fun parse(listing: String): List<Entry> =
        listing
            .lineSequence()
            .mapNotNull { line ->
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
            .toList()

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
