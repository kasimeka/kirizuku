package moe.shizuku.manager.ext.settings

import android.content.Context
import android.provider.Settings
import java.util.Base64
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.SettingsTable
import moe.shizuku.manager.start.hasWriteSecureSettings
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/** What one look at a setting gave. */
internal sealed interface Reading {
    /** @param value null when the setting is not there. */
    data class Known(val value: String?) : Reading

    /** Only the shell may read it, and there is none. */
    data object Unreadable : Reading
}

/** Android's settings of the user this app runs for: by itself where Android lets it, and else through Shizuku. */
internal class SettingsDevice(private val context: Context) {
    private val userId = UserId.self().value

    fun read(settings: Set<AndroidSetting>): Map<AndroidSetting, Reading> {
        val direct = settings.associateWith(::readDirect)
        val forShell = direct.filterValues { it == Reading.Unreadable }.keys
        return if (forShell.isEmpty()) direct else direct + readThroughShell(forShell.toList())
    }

    /** False when Android kept the setting as it was; null for [value] deletes it. */
    fun write(setting: AndroidSetting, value: String?): Boolean {
        if (Shizuku.pingBinder()) {
            val place = "${setting.table.wire} ${setting.name.quoted()}"
            val command = if (value == null) "delete $place" else "put $place ${value.quoted()}"
            val _ = ShizukuShell.ok("settings --user $userId $command")
        } else if (value != null) {
            writeDirect(setting, value)
        }
        return read(setOf(setting))[setting] == Reading.Known(value)
    }

    /** Without the values, which `settings list` prints among the names. Null without Shizuku. */
    fun names(): List<AndroidSetting>? {
        if (!Shizuku.pingBinder()) return null
        return SettingsTable.entries.flatMap { table ->
            val command = "content query --user $userId --uri content://settings/${table.wire} --projection name"
            runShellCommand(command)
                .orEmpty()
                .lineSequence()
                .mapNotNull { AndroidSetting.of(table, it.substringAfter("name=", "")) }
                .sorted()
                .toList()
        }
    }

    private fun readDirect(setting: AndroidSetting): Reading =
        try {
            val value =
                when (setting.table) {
                    SettingsTable.SYSTEM -> Settings.System.getString(context.contentResolver, setting.name)
                    SettingsTable.SECURE -> Settings.Secure.getString(context.contentResolver, setting.name)
                    SettingsTable.GLOBAL -> Settings.Global.getString(context.contentResolver, setting.name)
                }
            // Hidden ones read as 0, so anything else is true.
            val isHidden = EnvironmentUtils.isDebugSwitchReadRedacted(setting.name) && (value == null || value == "0")
            if (isHidden) Reading.Unreadable else Reading.Known(value)
        } catch (_: SecurityException) {
            Reading.Unreadable
        }

    /** In Base64, as a value may have lines of its own. */
    private fun readThroughShell(settings: List<AndroidSetting>): Map<AndroidSetting, Reading> {
        val script =
            settings.joinToString("; ") {
                "settings --user $userId get ${it.table.wire} ${it.name.quoted()} | base64 -w 0; echo"
            }
        val lines = runShellCommand(script)?.lines().orEmpty()
        return settings.withIndex().associate { (index, setting) ->
            setting to (lines.getOrNull(index)?.let(::shellReading) ?: Reading.Unreadable)
        }
    }

    private fun writeDirect(setting: AndroidSetting, value: String) {
        if (!context.hasWriteSecureSettings()) return
        val _ = runCatching {
            when (setting.table) {
                // Android lets no app write these but a few of its own.
                SettingsTable.SYSTEM -> false
                SettingsTable.SECURE -> Settings.Secure.putString(context.contentResolver, setting.name, value)
                SettingsTable.GLOBAL -> Settings.Global.putString(context.contentResolver, setting.name, value)
            }
        }
    }
}

/** `settings get` ends each value with a new line, and says `null` for a setting that is not there. */
internal fun shellReading(base64: String): Reading? {
    if (base64.isEmpty()) return null
    val printed =
        try {
            String(Base64.getDecoder().decode(base64))
        } catch (_: IllegalArgumentException) {
            return null
        }
    return Reading.Known(printed.removeSuffix("\n").takeIf { it != "null" })
}

internal fun String.quoted(): String = "'" + replace("'", "'\\''") + "'"
