package moe.shizuku.manager.manage

import android.os.Looper
import moe.shizuku.manager.utils.runShellCommand

/** What `settings` prints for a setting that was never set. */
internal const val NEVER_SET = "null"

/**
 * A global setting that Android may hide from this app, or null without an answer: there is no server, or this is the
 * main thread, which it could hold up.
 */
internal fun readAsServer(name: String): String? {
    if (Looper.myLooper() == Looper.getMainLooper()) return null
    return runCatching { runShellCommand("settings get global $name") }.getOrNull()?.trim()?.ifEmpty { null }
}
