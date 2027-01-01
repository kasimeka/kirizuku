package moe.shizuku.manager.start

import android.content.Context
import android.os.Looper
import android.provider.Settings
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.runShellCommand
import moe.shizuku.manager.utils.shellQuote
import rikka.shizuku.Shizuku

/** What became of a write to one of Android's settings. */
internal enum class SettingWrite(val took: Boolean) {
    WRITTEN(took = true),

    /** Taken, where this app may not read the value back: Android 17 hides the debugging switches. */
    UNCHECKED(took = true),

    /** Taken, and the setting reads otherwise: Android changed it back. */
    NOT_KEPT(took = false),
    REFUSED(took = false),
}

/** One of Android's tables of settings, by its name in the shell. */
enum class SettingTable(val wire: String) {
    GLOBAL("global"),
    SECURE("secure"),
}

/**
 * The first way that works: this app itself, then the server, then root. Root is for what Android refuses this app, and
 * is not asked about what Android changes back. Null is a way that is not there. A write that [endsServer] is not for
 * the server: nobody might be left to put the setting back.
 */
internal fun writeInTurn(
    direct: () -> SettingWrite,
    server: (() -> SettingWrite)?,
    root: (() -> SettingWrite)?,
    endsServer: () -> Boolean = { false },
): SettingWrite {
    val byApp = direct()
    if (byApp.took) return byApp
    val byServer = server?.takeUnless { endsServer() }?.invoke() ?: byApp
    return when {
        byServer.took -> byServer
        byApp == NOT_KEPT || byServer == NOT_KEPT -> NOT_KEPT
        else -> root?.invoke() ?: REFUSED
    }
}

/**
 * Writes [name], or deletes it when [value] is null. [isKept] reads it back; null where that says nothing. The server
 * and root are left out on the main thread, which they could hold up.
 */
internal fun Context.writeSetting(
    table: SettingTable,
    name: String,
    value: String?,
    isKept: (() -> Boolean)?,
    endsServer: () -> Boolean = { false },
): SettingWrite {
    fun checked(took: Boolean): SettingWrite =
        when {
            !took -> REFUSED
            isKept == null -> UNCHECKED
            else -> if (isKept()) WRITTEN else NOT_KEPT
        }
    // Each user has their own secure settings, and the shell is the main user's.
    val settings = "settings --user ${UserId.self().value}"
    val command =
        if (value == null) "$settings delete ${table.wire} $name"
        else "$settings put ${table.wire} $name ${shellQuote(value)}"
    val mayWait = Looper.myLooper() != Looper.getMainLooper()
    return writeInTurn(
        direct = { checked(putSetting(table, name, value)) },
        server =
            { checked(runCatching { runShellCommand("$command && echo ok") }.getOrNull().saysOk()) }.takeIf {
                mayWait && Shizuku.pingBinder()
            },
        root = { checked(runAsRoot(command)) }.takeIf { mayWait && ShizukuSettings.getRootWorked() },
        endsServer,
    )
}

/** By this app itself, whether or not it lasts. */
internal fun Context.putSetting(table: SettingTable, name: String, value: String?): Boolean =
    runCatching {
            when (table) {
                GLOBAL -> Settings.Global.putString(contentResolver, name, value)
                SECURE -> Settings.Secure.putString(contentResolver, name, value)
            }
        }
        .getOrDefault(false)

/** `settings` prints nothing when it is done, and deleting prints a count first. */
internal fun String?.saysOk(): Boolean = this != null && lines().last() == "ok"

internal fun SettingWrite.orLog(name: String): SettingWrite = also {
    if (!it.took) {
        Log.event(SettingsWrite(if (Looper.myLooper() == Looper.getMainLooper()) MAIN_THREAD else FAILED, name))
    }
}
