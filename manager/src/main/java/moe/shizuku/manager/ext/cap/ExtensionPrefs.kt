package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.core.content.edit
import java.io.File
import moe.shizuku.manager.ext.manifest.ExtensionId
import org.json.JSONObject

/** Each extension's own settings, in `<filesDir>/extension_data/<id>/prefs.json`. */
class ExtensionPrefs(private val context: Context) {
    fun <T> use(id: ExtensionId, work: (JSONObject) -> T): T = synchronized(lock) { work(load(id)) }

    private fun load(id: ExtensionId): JSONObject {
        val file = prefsFile(context, id) ?: return JSONObject()
        if (file.isFile && file.length() <= PREFS_BYTES_MAX) {
            return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
        }
        // One-time migration from legacy flat SharedPreferences.
        val legacy = context.getSharedPreferences(LEGACY_PREFIX + id.value, Context.MODE_PRIVATE)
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
        val file = prefsFile(context, id) ?: return false
        val dir = file.parentFile ?: return false
        if (!dir.exists() && !dir.mkdirs()) return false
        val payload = json.toString().toByteArray(Charsets.UTF_8)
        if (payload.size > PREFS_BYTES_MAX) return false
        val tmp = File(dir, "prefs.json.tmp")
        tmp.writeBytes(payload)
        if (!tmp.renameTo(file)) {
            file.writeBytes(payload)
            tmp.delete()
        }
        return true
    }

    companion object {
        private const val DATA_ROOT_DIR = "extension_data"
        private const val PREFS_FILE_NAME = "prefs.json"
        private const val LEGACY_PREFIX = "ext_prefs_"
        private const val PREFS_BYTES_MAX = 256 * 1024
        private val lock = Any()

        /** Returns the canonical isolated data directory for [id], or null if the path escapes `extension_data/`. */
        fun dataDir(context: Context, id: ExtensionId): File? {
            val root = File(context.applicationContext.filesDir, DATA_ROOT_DIR).canonicalFile
            val target = File(root, id.value).canonicalFile
            return target.takeIf { it.parentFile == root }
        }

        fun clearData(context: Context, id: ExtensionId) {
            synchronized(lock) {
                dataDir(context, id)?.deleteRecursively()
                context.getSharedPreferences(LEGACY_PREFIX + id.value, Context.MODE_PRIVATE).edit { clear() }
            }
        }

        private fun prefsFile(context: Context, id: ExtensionId): File? =
            dataDir(context, id)?.let { File(it, PREFS_FILE_NAME) }
    }
}
