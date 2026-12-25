package moe.shizuku.manager.toolbox

import android.content.Context
import androidx.annotation.StringRes
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.users.UserPackage

/** Shell commands, so every call is off the main thread. */
interface ForegroundHold {
    fun hasWork(): Boolean

    /** [foreground] is the package in front, or null when it could not be read. */
    fun applyFor(foreground: String?)

    fun restore()

    /** Logged when a pass of [applyFor] or [restore] throws. */
    val passFailed: HidingWhat

    /** The watch's notification while nothing else is being watched for. */
    fun notice(): WatchNotice
}

data class WatchNotice(@param:StringRes val title: Int, @param:StringRes val text: Int)

/** Restored with the settings, after them; [afterRestore] puts the extension's services back in step. */
class SliceBackup(
    /** Keys of the settings file that are state, not settings. */
    val excludedKeys: Set<String> = emptySet(),
    val files: List<BackupFile> = emptyList(),
    val apps: BackupApps? = null,
    val afterRestore: (Context) -> Unit = {},
)

/** A preferences file of the extension's own, kept whole under [key]. */
data class BackupFile(val key: String, val file: String, val whenAbsent: WhenAbsent)

/** What restoring a backup that lacks a [BackupFile] does to it. */
enum class WhenAbsent {
    /** Empties it, and a section that cannot be read counts as empty. */
    CLEAR,

    /** Leaves it alone, and a section that cannot be read refuses the backup. */
    KEEP,
}

/** Apps the platform keeps a state for, under [key]: read and written through the shell, so only while it runs. */
interface BackupApps {
    val key: String

    fun read(): Set<UserPackage>

    fun write(app: UserPackage, on: Boolean)
}
