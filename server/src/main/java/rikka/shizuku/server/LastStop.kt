package rikka.shizuku.server

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream

/**
 * The stop that no start has ended since, left by the server that went with it. A user of the phone who was not running
 * then cannot be told, and their kirizuku finds it here when it wakes.
 */
data class LastStop(
    val bootId: BootId?,
    /** Two stops of one boot differ in it. */
    val at: ElapsedMs,
    val stoppedBy: Int,
    val isUntilStart: Boolean,
) {
    override fun toString(): String = "${bootId?.value ?: UNKNOWN} ${at.value} $stoppedBy $isUntilStart"

    /** Blocking, and never thrown from: the server goes whether or not it could leave this. */
    internal fun leave() {
        val _ = runCatching {
            clear()
            FileOutputStream(Os.open(PATH, NEW_FLAGS, FILE_MODE)).use {
                Os.fchmod(it.fd, FILE_MODE)
                it.write(toString().toByteArray())
                Os.fsync(it.fd)
            }
        }
    }

    companion object {
        /** Where every app can read and only the shell and root can write. */
        private const val PATH = "/data/local/tmp/kirizuku.stopped"
        private const val FILE_MODE = 0b110_100_100
        private const val UNKNOWN = "-"
        private const val FIELDS = 4

        /** Anything there is the shell's to replace, and a link would have root write elsewhere. */
        private val NEW_FLAGS =
            OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW

        fun parse(left: String): LastStop? {
            val fields = left.trim().split(' ')
            if (fields.size != FIELDS) return null
            return LastStop(
                bootId = fields[0].takeIf { it != UNKNOWN }?.let(BootId::of),
                at = ElapsedMs(fields[1].toLongOrNull() ?: return null),
                stoppedBy = fields[2].toIntOrNull() ?: return null,
                isUntilStart = fields[3].toBooleanStrictOrNull() ?: return null,
            )
        }

        fun read(): LastStop? {
            val file = File(PATH)
            // Opening a pipe would wait for a writer.
            return if (file.isFile) runCatching { parse(file.readText()) }.getOrNull() else null
        }

        internal fun clear() {
            val _ = File(PATH).delete()
        }
    }
}
