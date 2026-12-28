package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.core.content.edit
import java.io.File
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.storage.open
import org.json.JSONObject

internal val STORED_EXTENSION_DATA = StoredFiles("extension_data", Area.CREDENTIAL, Keeping.KEPT)

/** Each extension's own settings, in `<filesDir>/extension_data/<id>/prefs.json`. */
class ExtensionPrefs(private val context: Context) {
    fun <T> use(id: ExtensionId, work: (JSONObject) -> T): T = synchronized(lock) { work(known(id) ?: load(id)) }

    /** What was read before, unless the file is another one since, as after a restored backup. */
    private fun known(id: ExtensionId): JSONObject? =
        read[id]?.takeIf { it.of == prefsFile(context, id)?.let { file -> Stamp(file) } }?.json

    private fun load(id: ExtensionId): JSONObject {
        val file = prefsFile(context, id) ?: return JSONObject()
        return parse(id, file).also { read[id] = Read(Stamp(file), it) }
    }

    private fun parse(id: ExtensionId, file: File): JSONObject {
        if (file.isFile && file.length() <= PREFS_BYTES_MAX) {
            return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
        }
        // One-time migration from legacy flat SharedPreferences.
        val legacy = legacy(id).open(context)
        val migrated = JSONObject()
        if (legacy.all.isNotEmpty()) {
            legacy.all.forEach { (k, v) -> if (v is Boolean) migrated.put(k, v) }
            save(id, migrated)
            legacy.edit { clear() }
        }
        return migrated
    }

    /** Inside [use]. False when it would grow past what one extension may keep. */
    fun save(id: ExtensionId, json: JSONObject): Boolean {
        // The caller changed the very object that is kept, which must not outlive a write that fails.
        read.remove(id)
        val isSaved = write(id, json)
        if (isSaved) prefsFile(context, id)?.let { read[id] = Read(Stamp(it), json) }
        return isSaved
    }

    private fun write(id: ExtensionId, json: JSONObject): Boolean {
        val file = prefsFile(context, id) ?: return false
        val dir = file.parentFile ?: return false
        if (!dir.exists() && !dir.mkdirs()) return false
        val payload = json.toString().toByteArray(Charsets.UTF_8)
        if (payload.size > PREFS_BYTES_MAX) return false
        val tmp = File(dir, ".prefs.json.tmp")
        tmp.writeBytes(payload)
        if (!tmp.renameTo(file)) {
            file.writeBytes(payload)
            tmp.delete()
        }
        return true
    }

    companion object {
        private const val PREFS_FILE_NAME = "prefs.json"
        private const val LEGACY_PREFIX = "ext_prefs_"
        private const val PREFS_BYTES_MAX = 256 * 1024
        private val lock = Any()

        private data class Stamp(val modifiedMs: Long, val sizeBytes: Long) {
            constructor(file: File) : this(file.lastModified(), file.length())
        }

        private class Read(val of: Stamp, val json: JSONObject)

        /** One per installed extension, each of at most [PREFS_BYTES_MAX]. */
        private val read = HashMap<ExtensionId, Read>()

        /** Read into the file above before every backup, so no backup has one. */
        private fun legacy(id: ExtensionId) = StoredPreferences(LEGACY_PREFIX + id.value, Area.CREDENTIAL)

        /** Returns the canonical isolated data directory for [id], or null if the path escapes `extension_data/`. */
        fun dataDir(context: Context, id: ExtensionId): File? {
            val root = STORED_EXTENSION_DATA.file(context).canonicalFile
            val target = File(root, id.value).canonicalFile
            return target.takeIf { it.parentFile == root }
        }

        fun clearData(context: Context, id: ExtensionId) {
            synchronized(lock) {
                read.remove(id)
                dataDir(context, id)?.deleteRecursively()
                legacy(id).open(context).edit { clear() }
            }
        }

        private fun prefsFile(context: Context, id: ExtensionId): File? =
            dataDir(context, id)?.let { File(it, PREFS_FILE_NAME) }
    }
}
