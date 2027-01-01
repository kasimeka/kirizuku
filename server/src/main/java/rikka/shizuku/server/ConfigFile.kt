package rikka.shizuku.server

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kirizuku.log.Log
import kirizuku.log.ServerEvent
import kirizuku.log.ShellUser

/**
 * Where the permissions of [level] are saved. Those for root are where root alone can write: every app that may use ADB
 * can write the shell's folder, and would give itself root there.
 */
internal class ConfigFile(private val level: PowerLevel) {
    private val file =
        when (level) {
            PowerLevel.ADB -> File("/data/user_de/0/com.android.shell/shizuku.json")
            PowerLevel.ROOT -> File(ROOT_FOLDER, "kirizuku.json")
        }
    private val next = File("${file.path}.new")

    /** Null when there is a file that cannot be read: that says nothing about who is allowed. */
    fun load(): ShizukuConfig? = asOwner(::read)

    /** Whether it was written. */
    fun write(config: ShizukuConfig): Boolean = asOwner { replace(config) }

    private fun <T> asOwner(work: () -> T): T = if (level == PowerLevel.ROOT) work() else ShellUser.act(work)

    private fun read(): ShizukuConfig? {
        // O_NONBLOCK: a pipe in the file's place would hold the server up until somebody writes to it.
        // Open with O_NOFOLLOW and validate via fstat(fd) to prevent symlink-swap TOCTOU between stat and open.
        val fd =
            try {
                Os.open(file.path, READ_FLAGS, 0)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.ENOENT) {
                    Log.event(ServerEvent.ConfigCreated)
                    return ShizukuConfig()
                }
                Log.event(ServerEvent.ConfigUnreadable(e))
                return null
            }
        val stream = FileInputStream(fd)
        return try {
            val st = Os.fstat(fd)
            val check =
                validateConfigFile(
                    FileSecurityStat(
                        isRegularFile = OsConstants.S_ISREG(st.st_mode),
                        uid = st.st_uid,
                        mode = st.st_mode,
                        sizeBytes = st.st_size,
                    ),
                    expectedUid = if (level == PowerLevel.ROOT) ROOT_UID else ShellUser.UID,
                )
            when (check) {
                ConfigFileCheck.Valid -> {
                    val raw = stream.bufferedReader().use { it.readText() }
                    if (raw.isBlank()) ShizukuConfig() else ShizukuConfig.fromJson(raw)
                }
                ConfigFileCheck.NotRegularFile,
                is ConfigFileCheck.WrongOwner,
                is ConfigFileCheck.UnsafePermissions,
                is ConfigFileCheck.TooLarge -> {
                    Log.event(ServerEvent.ConfigUnreadable(SecurityException("Rejected config file: $check")))
                    null
                }
            }
        } catch (
            // Whatever is wrong with the file, the server starts with no saved permissions.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ConfigUnreadable(tr))
            null
        } finally {
            // Closing FileInputStream closes the underlying FileDescriptor as well.
            val _ = runCatching { stream.close() }
        }
    }

    /**
     * Through a file that is made anew each time. Every app that may use ADB can put a link or a pipe in its place, and
     * opening a pipe would hold up whoever asks for a permission until somebody reads from it.
     */
    private fun replace(config: ShizukuConfig): Boolean =
        try {
            if (level == PowerLevel.ROOT) makeRootFolder()
            val _ = next.delete()
            FileOutputStream(Os.open(next.path, NEW_FLAGS, CONFIG_FILE_MODE)).use {
                it.write(config.toJson().toString().toByteArray())
                Os.fsync(it.fd)
            }
            Os.rename(next.path, file.path)
            true
        } catch (
            // Any failure of the write leaves the old file in place.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.ConfigWriteFailed(tr))
            false
        }

    /** What gives root makes this folder; a phone that has root in another way may lack it. */
    private fun makeRootFolder() {
        try {
            Os.mkdir(ROOT_FOLDER, ROOT_FOLDER_MODE)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EEXIST) throw IOException(e)
        }
    }

    private companion object {
        const val ROOT_UID = 0
        val READ_FLAGS = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val NEW_FLAGS = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW
        const val ROOT_FOLDER = "/data/adb"
        const val ROOT_FOLDER_MODE = 0b111_000_000
    }
}
