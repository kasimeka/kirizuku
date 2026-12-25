package moe.shizuku.manager.ext.store

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import androidx.core.content.edit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.runtime.ExtensionLogEvent
import moe.shizuku.manager.ext.runtime.ExtensionLogger
import org.json.JSONArray
import org.json.JSONObject

sealed interface ExtensionSource {
    data class BuiltIn(val assetPrefix: String) : ExtensionSource

    data class User(val directory: File) : ExtensionSource
}

data class InstalledExtension(
    val manifest: ExtensionManifest,
    val source: ExtensionSource,
    val enabled: Boolean,
    val hidden: Boolean = false,
    val sourceRepo: String? = null,
) {
    val builtIn: Boolean
        get() = source is ExtensionSource.BuiltIn
}

sealed interface InstallResult {
    data class Ok(val manifest: ExtensionManifest) : InstallResult

    data class Err(val reason: String) : InstallResult
}

/** Manages built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`) Lua extensions. */
class ExtensionStore(
    filesDir: File,
    private val prefs: SharedPreferences,
    private val assets: AssetManager,
    private val logger: ExtensionLogger = ExtensionLogger.NOOP,
) {
    constructor(
        context: Context,
        logger: ExtensionLogger = ExtensionLogger.NOOP,
    ) : this(
        filesDir = context.applicationContext.filesDir,
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        assets = context.applicationContext.assets,
        logger = logger,
    )

    private val rootDir: File = File(filesDir, EXTENSIONS_DIR)

    fun preludeSource(): String =
        assets.open("extensions/_prelude.lua").bufferedReader().use { it.readText() }

    fun listBuiltIn(): List<InstalledExtension> {
        val entries = runCatching { assets.list("extensions") }.getOrNull() ?: return emptyList()
        return entries
            .filter { !it.startsWith("_") }
            .mapNotNull { id ->
                val enabledPref = prefs.contains(enabledKey(id))
                val hiddenPref = prefs.contains(hiddenKey(id))
                val enabled = prefs.getBoolean(enabledKey(id), true)
                val hidden = prefs.getBoolean(hiddenKey(id), false)
                val repo = prefs.getString(repoKey(id), null) ?: OFFICIAL_REPO
                // Disabled modules serve metadata from cache without touching Lua or creating a VM.
                if (enabledPref && !enabled) {
                    readCachedManifest(id)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached,
                            source = ExtensionSource.BuiltIn("extensions/$id"),
                            enabled = false,
                            hidden = if (hiddenPref) hidden else !cached.defaultInstalled,
                            sourceRepo = repo,
                        )
                    }
                }
                val prefix = "extensions/$id"
                val manifestSrc =
                    runCatching { assets.open("$prefix/manifest.lua").bufferedReader().use { it.readText() } }
                        .getOrNull() ?: return@mapNotNull null
                when (val parsed = ManifestLoader.load(manifestSrc)) {
                    is ManifestResult.Ok -> {
                        cacheManifest(parsed.manifest)
                        val resolvedHidden = if (hiddenPref) hidden else !parsed.manifest.defaultInstalled
                        val resolvedEnabled = if (enabledPref) enabled else parsed.manifest.defaultInstalled
                        InstalledExtension(
                            manifest = parsed.manifest,
                            source = ExtensionSource.BuiltIn(prefix),
                            enabled = resolvedEnabled,
                            hidden = resolvedHidden,
                            sourceRepo = repo,
                        )
                    }
                    is ManifestResult.Err -> {
                        logger.log(ExtensionLogEvent.LOAD_FAILED, id)
                        null
                    }
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    fun listUser(): List<InstalledExtension> {
        val dirs = rootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: return emptyList()
        return dirs
            .mapNotNull { dir ->
                val dirId = dir.name
                val enabled = prefs.getBoolean(enabledKey(dirId), true)
                val hidden = prefs.getBoolean(hiddenKey(dirId), false)
                val repo = prefs.getString(repoKey(dirId), null)
                if (!enabled) {
                    readCachedManifest(dirId)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached,
                            source = ExtensionSource.User(dir),
                            enabled = false,
                            hidden = hidden,
                            sourceRepo = repo,
                        )
                    }
                }
                val manifestFile = File(dir, "manifest.lua")
                if (!manifestFile.isFile) return@mapNotNull null
                val src = runCatching { manifestFile.readText() }.getOrNull() ?: return@mapNotNull null
                when (val parsed = ManifestLoader.load(src)) {
                    is ManifestResult.Ok -> {
                        val id = parsed.manifest.id.value
                        cacheManifest(parsed.manifest)
                        InstalledExtension(
                            manifest = parsed.manifest,
                            source = ExtensionSource.User(dir),
                            enabled = prefs.getBoolean(enabledKey(id), true),
                            hidden = prefs.getBoolean(hiddenKey(id), false),
                            sourceRepo = prefs.getString(repoKey(id), null) ?: repo,
                        )
                    }
                    is ManifestResult.Err -> null
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    /**
     * Merges user-installed extensions over built-in APK assets by [ExtensionId] so downloaded updates from
     * `kasimeka/kirizuku-extensions` override the bundled copy seamlessly.
     */
    fun listEffective(): List<InstalledExtension> {
        val merged = LinkedHashMap<String, InstalledExtension>()
        listBuiltIn().forEach { merged[it.manifest.id.value] = it }
        listUser().forEach { merged[it.manifest.id.value] = it }
        return merged.values.sortedBy { it.manifest.name.lowercase() }
    }

    fun isEnabled(id: ExtensionId): Boolean = prefs.getBoolean(enabledKey(id.value), true)

    fun readEntrySource(extension: InstalledExtension): String {
        val entry = extension.manifest.entry
        return when (val source = extension.source) {
            is ExtensionSource.BuiltIn ->
                assets.open("${source.assetPrefix}/$entry").bufferedReader().use { it.readText() }
            is ExtensionSource.User -> File(source.directory, entry).readText()
        }
    }

    fun readModuleSource(extension: InstalledExtension, moduleName: String): String? {
        val normalized = moduleName.replace('.', '/') + ".lua"
        if (!ManifestLoader.isSafeRelativePath(normalized)) return null
        return when (val source = extension.source) {
            is ExtensionSource.BuiltIn ->
                runCatching {
                    assets.open("${source.assetPrefix}/$normalized").bufferedReader().use { it.readText() }
                }.getOrNull()
            is ExtensionSource.User -> {
                val dir = source.directory
                val target = File(dir, normalized)
                val canonicalRoot = dir.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(canonicalRoot) || !target.isFile) null else target.readText()
            }
        }
    }

    /** Parses and validates a package archive or single `.lua` file before asking the user for capability approval. */
    fun inspectPackage(bytes: ByteArray, fileName: String): ManifestResult {
        if (bytes.size > MAX_ARCHIVE_BYTES) {
            return ManifestResult.Err("package exceeds ${MAX_ARCHIVE_BYTES / (1024 * 1024)} MB limit")
        }
        if (fileName.endsWith(".lua", ignoreCase = true)) {
            return ManifestLoader.load(bytes.toString(Charsets.UTF_8))
        }
        val files = extractToMemory(bytes) ?: return ManifestResult.Err("invalid extension archive")
        val manifestSrc = files["manifest.lua"]?.toString(Charsets.UTF_8)
            ?: return ManifestResult.Err("archive is missing manifest.lua")
        return ManifestLoader.load(manifestSrc)
    }

    fun installPackage(bytes: ByteArray, fileName: String, sourceRepo: String? = null): InstallResult {
        if (bytes.size > MAX_ARCHIVE_BYTES) {
            return InstallResult.Err("package exceeds ${MAX_ARCHIVE_BYTES / (1024 * 1024)} MB limit")
        }
        val files =
            if (fileName.endsWith(".lua", ignoreCase = true)) {
                mapOf("manifest.lua" to bytes, ExtensionManifest.DEFAULT_ENTRY to bytes)
            } else {
                extractToMemory(bytes) ?: return InstallResult.Err("invalid or unsafe extension archive")
            }
        val manifestSrc = files["manifest.lua"]?.toString(Charsets.UTF_8)
            ?: return InstallResult.Err("missing manifest.lua")
        val manifest =
            when (val parsed = ManifestLoader.load(manifestSrc)) {
                is ManifestResult.Ok -> parsed.manifest
                is ManifestResult.Err -> return InstallResult.Err(parsed.reason)
            }
        if (!files.containsKey(manifest.entry)) {
            return InstallResult.Err("missing entry file: ${manifest.entry}")
        }
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            return InstallResult.Err("cannot create extensions directory")
        }
        val staging = File(rootDir, ".installing-${manifest.id.value}")
        staging.deleteRecursively()
        if (!staging.mkdirs()) return InstallResult.Err("cannot create staging directory")
        try {
            files.forEach { (relPath, data) ->
                val out = File(staging, relPath)
                out.parentFile?.mkdirs()
                out.writeBytes(data)
            }
            val dest = File(rootDir, manifest.id.value)
            dest.deleteRecursively()
            if (!staging.renameTo(dest)) {
                staging.deleteRecursively()
                return InstallResult.Err("cannot finalize extension directory")
            }
            prefs.edit {
                putBoolean(enabledKey(manifest.id.value), true)
                putBoolean(hiddenKey(manifest.id.value), false)
                if (!sourceRepo.isNullOrBlank()) {
                    putString(repoKey(manifest.id.value), sourceRepo)
                }
            }
            cacheManifest(manifest)
            logger.log(ExtensionLogEvent.INSTALLED, manifest.id.value)
            return InstallResult.Ok(manifest)
        } catch (e: Exception) {
            staging.deleteRecursively()
            return InstallResult.Err(e.message ?: "install failed")
        }
    }

    fun setEnabled(id: ExtensionId, enabled: Boolean) {
        prefs.edit { putBoolean(enabledKey(id.value), enabled) }
    }

    fun isHidden(id: ExtensionId): Boolean = prefs.getBoolean(hiddenKey(id.value), false)

    fun setHidden(id: ExtensionId, hidden: Boolean) {
        prefs.edit { putBoolean(hiddenKey(id.value), hidden) }
    }

    fun cacheManifest(manifest: ExtensionManifest) {
        val obj =
            JSONObject()
                .put("id", manifest.id.value)
                .put("name", manifest.name)
                .put("version", manifest.version)
                .put("description", manifest.description)
                .put("icon", manifest.icon)
                .put("api", manifest.api)
                .put("minSdk", manifest.minSdk)
                .put("entry", manifest.entry)
                .put("hasUi", manifest.hasUi)
                .put("defaultInstalled", manifest.defaultInstalled)
                .put("capabilities", JSONArray(manifest.capabilities.map { it.id }))
                .put(
                    "hooks",
                    JSONObject()
                        .put("isSupported", manifest.hooks.isSupported)
                        .put("isActive", manifest.hooks.isActive)
                        .put("switch", manifest.hooks.switch)
                        .put("onServerStart", manifest.hooks.onServerStart),
                )
        prefs.edit { putString(metaKey(manifest.id.value), obj.toString()) }
    }

    private fun readCachedManifest(id: String): ExtensionManifest? {
        val raw = prefs.getString(metaKey(id), null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val extId = ExtensionId.parse(obj.getString("id")) ?: return null
            val capsArr = obj.optJSONArray("capabilities") ?: JSONArray()
            val caps =
                buildSet {
                    for (i in 0 until capsArr.length()) {
                        Capability.fromId(capsArr.getString(i))?.let(::add)
                    }
                }
            val hooksObj = obj.optJSONObject("hooks") ?: JSONObject()
            ExtensionManifest(
                id = extId,
                name = obj.getString("name"),
                version = obj.getString("version"),
                description = obj.optString("description", ""),
                icon = obj.optString("icon", ExtensionManifest.DEFAULT_ICON).ifBlank { ExtensionManifest.DEFAULT_ICON },
                api = obj.getInt("api"),
                minSdk = obj.optInt("minSdk", 1),
                entry = obj.optString("entry", ExtensionManifest.DEFAULT_ENTRY),
                capabilities = caps,
                hooks =
                    ExtensionHooks(
                        isSupported = hooksObj.optBoolean("isSupported", false),
                        isActive = hooksObj.optBoolean("isActive", false),
                        switch = hooksObj.optBoolean("switch", false),
                        onServerStart = hooksObj.optBoolean("onServerStart", false),
                    ),
                hasUi = obj.optBoolean("hasUi", true),
                defaultInstalled = obj.optBoolean("defaultInstalled", true),
            )
        }.getOrNull()
    }

    fun uninstall(id: ExtensionId): Boolean {
        val dir = File(rootDir, id.value)
        val removed = !dir.exists() || dir.deleteRecursively()
        if (removed) {
            prefs.edit {
                remove(enabledKey(id.value))
                remove(hiddenKey(id.value))
                remove(metaKey(id.value))
                remove(repoKey(id.value))
            }
            logger.log(ExtensionLogEvent.REMOVED, id.value)
        }
        return removed
    }

    private fun extractToMemory(zipBytes: ByteArray): Map<String, ByteArray>? {
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        var entries = 0
        val ok = runCatching {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entries++
                    if (entries > MAX_ENTRIES) return null
                    if (entry.isDirectory) continue
                    val name = entry.name.removePrefix("./")
                    if (!ManifestLoader.isSafeRelativePath(name)) return null
                    val remaining = minOf(MAX_FILE_BYTES.toLong(), MAX_UNPACKED_BYTES - total).toInt()
                    val data = readBounded(zis, remaining) ?: return null
                    total += data.size
                    files[name] = data
                }
            }
        }
        return if (ok.isSuccess) files else null
    }

    private fun enabledKey(id: String): String = "enabled_$id"

    private fun hiddenKey(id: String): String = "hidden_$id"

    private fun metaKey(id: String): String = "meta_$id"

    private fun repoKey(id: String): String = "repo_$id"

    companion object {
        const val OFFICIAL_REPO = "kasimeka/kirizuku-extensions"
        private const val PREFS_NAME = "lua_extensions"
        private const val EXTENSIONS_DIR = "extensions"
        const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
        private const val MAX_UNPACKED_BYTES = 16 * 1024 * 1024
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val MAX_ENTRIES = 256
        private const val STREAM_BUFFER_BYTES = 8 * 1024

        /** Reads up to [maxBytes] from [input], returning `null` immediately if the stream exceeds the cap. */
        fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
            if (maxBytes < 0) return null
            val out = ByteArrayOutputStream(minOf(maxBytes, STREAM_BUFFER_BYTES))
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}
