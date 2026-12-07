package moe.shizuku.manager.utils

import android.annotation.SuppressLint
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ktx.isUserUnlockedCompat

/**
 * The app's own log, readable on the phone: logcat holds ~95 s on a busy device. A ring plus a file pruned to a day,
 * and logcat too. For what someone holding the phone would want; chatty code uses [Log] alone.
 */
// One function per level, plus what the log screen reads back: the whole surface of the app's own log.
@Suppress("TooManyFunctions")
object Diag {

    data class Entry(val at: Long, val level: Char, val tag: String, val message: String)

    private const val KEEP_MILLIS = 24 * 60 * 60 * 1000L

    private const val MAX_LINES = 4000

    private const val FILE_NAME = "shizuku-log.txt"

    /** A unit separator: stripped from messages, so it cannot appear in one. */
    private const val SEP = '\u001F'

    private const val FIELDS = 4

    private val lock = Any()
    private var loaded = false
    private val entries = ArrayDeque<Entry>()

    private fun file(): File = File(ShizukuApplication.application.filesDir, FILE_NAME)

    /**
     * Not before the first unlock (credential-encrypted storage); earlier lines are kept and appended after the file's.
     */
    private fun loadLocked() {
        if (loaded || !storageReady()) return
        loaded = true

        val earlier = entries.toList()
        entries.clear()

        val cutoff = System.currentTimeMillis() - KEEP_MILLIS
        var pruned = false
        val f = file()
        if (f.exists()) {
            runCatching {
                f.forEachLine { line ->
                    val entry = parseEntry(line) ?: return@forEachLine
                    if (entry.at < cutoff) pruned = true else entries.addLast(entry)
                }
            }
        }
        entries.addAll(earlier)
        while (entries.size > MAX_LINES) {
            entries.removeFirst()
            pruned = true
        }
        if (pruned || earlier.isNotEmpty()) runCatching { rewriteLocked() }
    }

    private fun storageReady(): Boolean = ShizukuApplication.application.isUserUnlockedCompat()

    private fun rewriteLocked() {
        val f = file()
        if (entries.isEmpty()) {
            f.delete()
            return
        }
        f.writeText(entries.joinToString("\n") { it.serialise() } + "\n")
    }

    private fun parseEntry(line: String): Entry? {
        val parts = line.split(SEP, limit = FIELDS)
        val at = parts.takeIf { it.size == FIELDS }?.first()?.toLongOrNull() ?: return null
        return Entry(at, parts[1].firstOrNull() ?: 'I', parts[2], parts.last())
    }

    private fun Entry.serialise(): String = "$at$SEP$level$SEP$tag$SEP$message"

    @SuppressLint("LogConditional") // Writing to logcat in release builds too is half of what this is for.
    private fun log(level: Char, tag: String, message: String, throwable: Throwable?) {
        val at = System.currentTimeMillis()
        // The stored line gets the exception's class and message; the stack goes to logcat only.
        val said =
            if (throwable == null) {
                message
            } else {
                "$message | ${throwable.javaClass.simpleName}: ${throwable.message}"
            }
        val clean = said.replace(SEP, ' ').replace('\n', ' ').trim()

        Log.println(
            when (level) {
                'E' -> Log.ERROR
                'W' -> Log.WARN
                'D' -> Log.DEBUG
                'V' -> Log.VERBOSE
                else -> Log.INFO
            },
            tag,
            clean + (throwable?.let { "\n" + Log.getStackTraceString(it) } ?: ""),
        )

        append(at, level, tag, clean)
    }

    /** For lines pulled from logcat: writing them back would re-import them on every pull (#122). */
    fun store(at: Long, level: Char, tag: String, message: String) =
        append(at, level, tag, message.replace(SEP, ' ').replace('\n', ' ').trim())

    private fun append(at: Long, level: Char, tag: String, clean: String) {
        synchronized(lock) {
            loadLocked()
            entries.addLast(Entry(at, level, tag, clean))
            while (entries.size > MAX_LINES) entries.removeFirst()
            if (loaded) runCatching { file().appendText("$at$SEP$level$SEP$tag$SEP$clean\n") }
        }
    }

    fun info(tag: String, message: String, throwable: Throwable? = null) = log('I', tag, message, throwable)

    fun warn(tag: String, message: String, throwable: Throwable? = null) = log('W', tag, message, throwable)

    fun error(tag: String, message: String, throwable: Throwable? = null) = log('E', tag, message, throwable)

    fun debug(tag: String, message: String, throwable: Throwable? = null) = log('D', tag, message, throwable)

    /** Oldest first, pruned on the way out too. */
    fun entries(): List<Entry> =
        synchronized(lock) {
            loadLocked()
            val cutoff = System.currentTimeMillis() - KEEP_MILLIS
            var dropped = false
            while (entries.isNotEmpty() && entries.first().at < cutoff) {
                entries.removeFirst()
                dropped = true
            }
            if (dropped) runCatching { rewriteLocked() }
            entries.toList()
        }

    /** Most talkative first. */
    fun tags(): List<String> =
        entries().groupingBy { it.tag }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    fun clear() {
        synchronized(lock) {
            loaded = true
            entries.clear()
            runCatching { file().delete() }
        }
        Log.i("ShizukuManager", "the log was cleared")
    }

    fun export(): File? {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = ShizukuApplication.application.getExternalFilesDir(null) ?: ShizukuApplication.application.filesDir
        val out = File(dir, "shizuku-log-$stamp.txt")
        return out.takeIf { write(it) }
    }

    /** The caller picks the place: a bug report uses the cache, so the provider never exposes external files. */
    fun write(file: File): Boolean =
        runCatching {
                file.writeText(entries().joinToString("\n", transform = ::line) + "\n")
                true
            }
            .getOrDefault(false)

    private fun line(entry: Entry): String = "${stamp(entry.at)} ${entry.level} ${entry.tag}: ${entry.message}"

    fun stamp(at: Long): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(at))
}
