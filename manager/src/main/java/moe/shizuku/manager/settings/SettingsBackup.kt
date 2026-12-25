package moe.shizuku.manager.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.BackupApps
import moe.shizuku.manager.toolbox.BackupFile
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.toolbox.SliceBackup
import moe.shizuku.manager.toolbox.ToolboxSlices
import moe.shizuku.manager.toolbox.WhenAbsent
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.worker.UpdateCheckWorker
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

/**
 * A file the user can keep of everything they configured, and put back after a reinstall.
 *
 * The preference files are written by name rather than through the app's own getters, because this has to include the
 * Toolbox slices' own (SliceBackup: the accessibility locks, the shell's bookmarks, not its history). Runtime
 * bookkeeping - the auth token, the ADB key, the last port, the last boot, the hiding originals - is left out on
 * purpose: those are facts about this install, not settings.
 */
object SettingsBackup {

    private const val FORMAT = "kirizuku-settings"
    private val ACCEPTED_FORMATS = setOf(FORMAT, "shizuku-next-settings")
    private const val VERSION = 1

    private const val KEY_FORMAT = "format"
    private const val KEY_VERSION = "version"
    private const val KEY_EXPORTED_AT = "exportedAt"
    private const val KEY_APP_VERSION = "appVersion"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_TYPE = "type"
    private const val KEY_VALUE = "value"

    /**
     * Keys that describe what the app is doing right now, or that must not travel in a plain file.
     *
     * The ADB private key and the intent auth token are per-install credentials. The rest are observations - boot
     * count, the last port, whether a hiding operation is in progress - and restoring an old observation would make the
     * app act on something that is no longer true.
     */
    private fun backups(): List<SliceBackup> = ToolboxSlices.ALL.mapNotNull { it.backup } + ExtensionHost.backups()

    private fun sliceFiles(): List<BackupFile> = backups().flatMap { it.files }

    private fun sliceApps(): List<BackupApps> = backups().mapNotNull { it.apps }

    private fun excludedKeys(): Set<String> =
        STATIC_EXCLUDED_KEYS + backups().flatMap { it.excludedKeys }

    private val STATIC_EXCLUDED_KEYS =
        setOf(
            "adbkey",
            // The software fallback is the other half of "adbkey": exporting it alone would put the
            // AES key in a plain file, and restoring it alone would point the app at a key that
            // cannot open the ciphertext this install holds.
            "adbkey_encryption_mode",
            "adbkey_software_key",
            "auth_token",
            "boot_count",
            "hiding_paused",
            "hiding_since",
            "hiding_vpn_client",
            "hotspot_displaces_wifi_build",
            "lastPromptedVersion",
            "last_notified_update",
            "last_adb_port",
            "last_adb_port_boot",
            "last_adb_transport",
            "manually_stopped",
            "mode",
            "persist_adb_port_auto",
            "persist_adb_port_refused_build",
            "running_start_method",
            "server_ran_since_boot",
            "setup_done",
        )

    /** The values remembered to put a hidden setting back, which are not settings themselves. */
    private val EXCLUDED_PREFIXES = listOf("hiding_originals_")

    data class Backup(
        val settings: Map<String, Value>,
        /** Null for a [WhenAbsent.KEEP] file the backup lacks, so it is left alone. */
        val files: Map<BackupFile, Map<String, Value>?>,
        /**
         * Null means it was not read because Shizuku was not running, so do not touch it. Stored as the lists store
         * copies: a bare package is the running user's copy.
         */
        val apps: Map<BackupApps, Set<UserPackage>?>,
    ) {
        val count: Int
            get() = settings.size + files.values.sumOf { it?.size ?: 0 } + apps.values.count { it != null }
    }

    sealed interface Value {
        fun write(editor: SharedPreferences.Editor, key: String)

        data class Bool(val value: Boolean) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putBoolean(key, value)
            }
        }

        data class Text(val value: String) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putString(key, value)
            }
        }

        data class IntValue(val value: Int) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putInt(key, value)
            }
        }

        data class LongValue(val value: Long) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putLong(key, value)
            }
        }

        data class FloatValue(val value: Float) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putFloat(key, value)
            }
        }

        data class StringSetValue(val value: Set<String>) : Value {
            override fun write(editor: SharedPreferences.Editor, key: String) {
                editor.putStringSet(key, value)
            }
        }
    }

    /** A name that says what the file is and when it was made. */
    fun fileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "kirizuku-settings-$stamp.json"
    }

    /** Writes the current settings to [uri], returning how many were written, or null on failure. */
    fun export(context: Context, uri: Uri): Int? {
        return runCatching {
                val settings = encode(ShizukuSettings.getPreferences())
                val files = sliceFiles().associateWith { encode(preferences(context, it)) }
                val apps = if (shellAvailable()) sliceApps().associateWith { it.read() } else emptyMap()
                val root =
                    JSONObject()
                        .put(KEY_FORMAT, FORMAT)
                        .put(KEY_VERSION, VERSION)
                        .put(KEY_EXPORTED_AT, SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
                        .put(KEY_APP_VERSION, BuildConfig.VERSION_NAME)
                        .put(KEY_SETTINGS, settings)
                files.forEach { (file, values) -> root.put(file.key, values) }
                val self = UserId.self()
                apps.forEach { (section, set) ->
                    root.put(section.key, JSONArray(set.map { it.stored(self) }.sorted()))
                }

                context.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write(root.toString(2).toByteArray(Charsets.UTF_8))
                } ?: return@runCatching null

                settings.length() + files.values.sumOf { it.length() } + apps.size
            }
            .getOrNull()
    }

    /** Reads a backup chosen by the user, or null when the file is not one of ours. */
    fun read(context: Context, uri: Uri): Backup? {
        return runCatching {
                val text =
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: return@runCatching null

                val root = JSONObject(text)
                if (root.optString(KEY_FORMAT) !in ACCEPTED_FORMATS) return@runCatching null
                if (root.optInt(KEY_VERSION, -1) != VERSION) return@runCatching null

                val settings = decode(root.getJSONObject(KEY_SETTINGS)) ?: return@runCatching null
                val files = sliceFiles().associateWith { file ->
                    when (file.whenAbsent) {
                        CLEAR -> root.optJSONObject(file.key)?.let(::decode) ?: emptyMap()
                        KEEP ->
                            root
                                .takeIf { it.has(file.key) }
                                ?.let { decode(it.getJSONObject(file.key)) ?: return@runCatching null }
                    }
                }
                val apps = sliceApps().associateWith { section ->
                    root.optJSONArray(section.key)?.let { array ->
                        decodePackages(array) ?: return@runCatching null
                    }
                }
                Backup(settings, files, apps)
            }
            .getOrNull()
    }

    /**
     * Replaces the current settings with [backup].
     *
     * Existing user-facing keys are removed first, not the whole preference file: clearing it would also take the auth
     * token and the ADB key, which are deliberately not in the backup.
     */
    fun apply(context: Context, backup: Backup): Int? {
        val oldApps =
            backup.apps.mapValues { (section, restored) ->
                if (restored != null && shellAvailable()) section.read() else null
            }

        val applied = writePreferences(context, backup) ?: return null

        // Put the services that are driven by these preferences back in step with them.
        ShizukuSettings.updateBootReceiver(context)
        ShizukuSettings.setWatchdog(context, ShizukuSettings.getWatchdog())
        HidingWatchService.refresh(context)
        UpdateCheckWorker.schedule(context)
        backups().forEach { it.afterRestore(context) }

        backup.apps.forEach { (section, restored) ->
            val old = oldApps[section]
            if (restored != null && old != null) {
                // A copy of a user this device lacks fails to write and changes nothing: the platform is the record.
                (old - restored).forEach { app -> section.write(app, false) }
                (restored - old).forEach { app -> section.write(app, true) }
            }
        }

        // The firewall list is this app's own record; the platform has to be asked to apply it.
        AppFirewall.reapplyNetworkBlocked(context)

        return applied
    }

    /**
     * Writes the backup's preference files, stopping at the first that fails; how many values were written, or null.
     */
    private fun writePreferences(context: Context, backup: Backup): Int? {
        val settings = backup.settings.filterKeys(::isEligible)
        val preferences = ShizukuSettings.getPreferences()
        val editor = preferences.edit()
        preferences.all.keys.filter(::isEligible).forEach { editor.remove(it) }
        settings.forEach { (key, value) -> value.write(editor, key) }

        val written =
            editor.commit() &&
                backup.files.all { (file, values) -> values == null || replaceAll(preferences(context, file), values) }
        return if (written) settings.size + backup.files.values.sumOf { it?.size ?: 0 } else null
    }

    // The commit's answer decides whether the restore goes on, and `edit {}` throws it away.
    @SuppressLint("UseKtx")
    private fun replaceAll(preferences: SharedPreferences, values: Map<String, Value>): Boolean {
        val editor = preferences.edit().clear()
        values.forEach { (key, value) -> value.write(editor, key) }
        return editor.commit()
    }

    private fun preferences(context: Context, file: BackupFile): SharedPreferences =
        context.applicationContext.getSharedPreferences(file.file, Context.MODE_PRIVATE)

    private fun isEligible(key: String): Boolean =
        key !in excludedKeys() && EXCLUDED_PREFIXES.none { key.startsWith(it) }

    private fun shellAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** An entry that names no app is dropped, as the lists drop one. */
    private fun decodePackages(array: JSONArray): Set<UserPackage>? {
        val self = UserId.self()
        return decodeStrings(array)?.mapNotNullTo(mutableSetOf()) { UserPackage.parse(it.trim(), self) }
    }

    /** Every item of [array] as a string, or null when one is not a string. */
    private fun decodeStrings(array: JSONArray): Set<String>? {
        val items = (0 until array.length()).map { array.opt(it) as? String }
        return if (null in items) null else items.filterNotNull().toSet()
    }

    private fun encode(preferences: SharedPreferences): JSONObject {
        val result = JSONObject()
        preferences.all.forEach { (key, value) ->
            if (!isEligible(key)) return@forEach
            encodeValue(value)?.let { result.put(key, it) }
        }
        return result
    }

    private fun decode(json: JSONObject): Map<String, Value>? {
        val result = mutableMapOf<String, Value>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.optJSONObject(key)?.let(::decodeValue) ?: return null
            result[key] = value
        }
        return result
    }

    private fun encodeValue(value: Any?): JSONObject? {
        return when (value) {
            is Boolean -> JSONObject().put(KEY_TYPE, "boolean").put(KEY_VALUE, value)
            is String -> JSONObject().put(KEY_TYPE, "string").put(KEY_VALUE, value)
            is Int -> JSONObject().put(KEY_TYPE, "int").put(KEY_VALUE, value)
            is Long -> JSONObject().put(KEY_TYPE, "long").put(KEY_VALUE, value)
            is Float ->
                value
                    .takeIf { it.isFinite() }
                    ?.let { finite ->
                        JSONObject().put(KEY_TYPE, "float").put(KEY_VALUE, finite)
                    }

            is Set<*> -> {
                val strings = value.mapNotNull { it as? String }
                if (strings.size != value.size) return null
                JSONObject().put(KEY_TYPE, "string_set").put(KEY_VALUE, JSONArray(strings.sorted()))
            }

            else -> null
        }
    }

    private fun decodeValue(json: JSONObject): Value? {
        if (!json.has(KEY_VALUE)) return null

        return when (json.optString(KEY_TYPE)) {
            "boolean" -> Value.Bool(json.optBoolean(KEY_VALUE))
            "string" -> Value.Text(json.optString(KEY_VALUE))
            "int" -> (json.opt(KEY_VALUE) as? Number)?.let { Value.IntValue(it.toInt()) }
            "long" -> (json.opt(KEY_VALUE) as? Number)?.let { Value.LongValue(it.toLong()) }
            "float" ->
                (json.opt(KEY_VALUE) as? Number)
                    ?.let { it.toFloat().takeIf { value -> value.isFinite() } }
                    ?.let { Value.FloatValue(it) }

            "string_set" -> json.optJSONArray(KEY_VALUE)?.let(::decodeStrings)?.let { Value.StringSetValue(it) }

            else -> null
        }
    }
}
