package moe.shizuku.manager.log

import java.util.concurrent.ThreadLocalRandom
import kotlinx.serialization.Serializable

/**
 * One record per unit of work, or one small record for an app event that is not work. Every subtype is a data class
 * whose fields are the record's fields; the JSON, the schema file and the readable line all come from these types.
 */
@Serializable
sealed interface Record {
    val level: Level

    /** The record as one line on the log screen; the full record is a tap away. */
    fun readable(): String
}

/**
 * A unit of work, written once by [Log.work] or [Opened.end] on every path. A throw becomes [error], unless it is a
 * cancellation, which the record answers through [cancelled].
 */
sealed interface Work : Record {
    var error: ErrorClass?

    fun cancelled() = Unit
}

/** Work a process death can cut short, so it also writes a short `begun` record: a begun with no end is visible. */
sealed interface LongWork : Work {
    val kind: WorkKind
}

enum class Level {
    INFO,
    ERROR,
}

enum class WorkKind {
    START,
    HIDING,
    LOCKED_BOOT,

    /** Written by the server, whose start record shares the begun's id. */
    SERVER,
}

enum class Process {
    APP,
    STARTER,
    SERVER,
    KISH,

    /** The stub app a hidden kirizuku leaves under its old name, which writes to logcat only. */
    STUB,
}

@Serializable
@JvmInline
value class RecordId(val value: Long) {
    companion object {
        /** Random rather than counted: records from earlier processes and other parts share the store. */
        fun next(): RecordId = RecordId(ThreadLocalRandom.current().nextLong() and Long.MAX_VALUE)
    }
}

@Serializable @JvmInline value class PackageName(val value: String)

/** An exception's class name, never its message: messages are free text, and free text can carry a secret. */
@Serializable
@JvmInline
value class ErrorClass(val value: String) {
    companion object {
        fun of(error: Throwable): ErrorClass = ErrorClass(error.javaClass.name)
    }
}

internal fun level(failed: Boolean): Level = if (failed) ERROR else INFO
