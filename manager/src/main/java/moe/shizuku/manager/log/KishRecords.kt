package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * kish's record, which its natives (kirizuku-api's kish/src/main/rust) write to logcat only, in the server's process and
 * in a terminal app's. The fields here must match what they write: KishRecordsTest checks their sample against the
 * schema file this type generates.
 */

enum class KishWhat(override val text: String, override val failed: Boolean) : Happening {
    WINDOW_SIZE_NOT_SET("kish could not resize the shell's window", true),
    WINDOW_SIZE_NOT_READ("kish could not read the terminal's window size", true),
    TERMINAL_NOT_RESTORED("kish could not put the terminal back as it was", true),
    PANICKED("kish's native code crashed", true),
}

/** Something kish's natives could not do and had no caller to tell. */
@Serializable
@SerialName("kish")
data class KishEvent(
    val what: KishWhat,
    /** The failing call and its errno's name, such as `TIOCSWINSZ: EBADF`, or where the panic was. */
    val error: String,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error)
}
