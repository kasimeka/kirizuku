package moe.shizuku.manager.settings

import java.io.File
import java.io.InputStream
import moe.shizuku.manager.storage.PreferenceValue
import moe.shizuku.manager.storage.ReadBackup
import moe.shizuku.manager.storage.ReadOutcome
import moe.shizuku.manager.storage.preferenceValueOf
import moe.shizuku.manager.toolbox.accessibility.STORED_KEEP_ALIVE
import moe.shizuku.manager.toolbox.autostart.STORED_AUTOSTART
import moe.shizuku.manager.toolbox.shell.STORED_BOOKMARKS
import org.json.JSONException
import org.json.JSONObject

/** The JSON file that versions before 3.0.0 made: the settings, two more preference files and the autostart list. */
internal object LegacyBackup {
    private val FORMATS = setOf("kirizuku-settings", "shizuku-next-settings")
    private const val VERSION = 1

    /** Far above any real one; the whole file is read into memory. */
    private const val CHARS_MAX = 8 * 1024 * 1024

    /** Null when it is not JSON, and so no backup of this kind. */
    fun read(input: InputStream, staging: File): ReadOutcome? {
        val reader = input.bufferedReader()
        reader.mark(1)
        if (reader.read() != '{'.code) return null
        reader.reset()
        val text = CharArray(CHARS_MAX).let { chars -> String(chars, 0, fill(reader, chars)) }
        return try {
            val root = JSONObject(text)
            if (root.optString("format") !in FORMATS || root.optInt("version") != VERSION) {
                ReadOutcome.Refused(NOT_A_BACKUP)
            } else {
                ReadOutcome.Ok(understand(root, staging))
            }
        } catch (_: JSONException) {
            ReadOutcome.Refused(DAMAGED)
        }
    }

    private fun fill(reader: java.io.Reader, chars: CharArray): Int {
        var length = 0
        while (length < chars.size) {
            val read = reader.read(chars, length, chars.size - length)
            if (read < 0) break
            length += read
        }
        return length
    }

    private fun understand(root: JSONObject, staging: File): ReadBackup {
        val keepAlive = root.optJSONObject("accessibility")?.let(::values).orEmpty()
        val bookmarks = root.optJSONObject("bookmarks")?.let(::values)
        return ReadBackup(
            preferences =
                buildMap {
                    put(
                        STORED_SETTINGS,
                        values(root.getJSONObject("settings")).filterKeys { STORED_SETTINGS.keeping(it) == KEPT },
                    )
                    put(STORED_KEEP_ALIVE, keepAlive)
                    if (bookmarks != null) put(STORED_BOOKMARKS, bookmarks)
                },
            files = emptySet(),
            values =
                root
                    .optJSONArray("autostart")
                    ?.let { mapOf(STORED_AUTOSTART to it.toString().encodeToByteArray()) }
                    .orEmpty(),
            folder = staging,
        )
    }

    private fun values(json: JSONObject): Map<String, PreferenceValue> =
        json.keys().asSequence().associateWith { key ->
            preferenceValueOf(json.getJSONObject(key)) ?: throw JSONException("no value for $key")
        }
}
