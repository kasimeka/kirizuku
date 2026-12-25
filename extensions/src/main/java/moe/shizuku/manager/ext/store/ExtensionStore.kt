package moe.shizuku.manager.ext.store

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import androidx.core.content.edit
import java.io.ByteArrayInputStream
import java.io.File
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

data class InstalledExtension(
    val manifest: ExtensionManifest,
    val builtIn: Boolean,
    val enabled: Boolean,
    val directory: File?,
    val assetPrefix: String?,
)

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
                val enabled = prefs.getBoolean(enabledKey(id), true)
                // Disabled modules serve metadata from cache without touching Lua or creating a VM.
                if (!enabled) {
                    readCachedManifest(id)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached,
                            builtIn = true,
                            enabled = false,
                            directory = null,
                            assetPrefix = "extensions/$id",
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
                        InstalledExtension(
                            manifest = parsed.manifest,
                            builtIn = true,
                            enabled = enabled,
                            directory = null,
                            assetPrefix = prefix,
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
                if (!enabled) {
                    readCachedManifest(dirId)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached,
                            builtIn = false,
                            enabled = false,
                            directory = dir,
                            assetPrefix = null,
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
                            builtIn = false,
                            enabled = prefs.getBoolean(enabledKey(id), true),
                            directory = dir,
                            assetPrefix = null,
                        )
                    }
                    is ManifestResult.Err -> null
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    fun isEnabled(id: ExtensionId): Boolean = prefs.getBoolean(enabledKey(id.value), true)

    fun readEntrySource(extension: InstalledExtension): String {
        val entry = extension.manifest.entry
        return if (extension.builtIn) {
            assets.open("${extension.assetPrefix}/$entry").bufferedReader().use { it.readText() }
        } else {
            File(requireNotNull(extension.directory), entry).readText()
        }
    }

    fun readModuleSource(extension: InstalledExtension, moduleName: String): String? {
        val normalized = moduleName.replace('.', '/') + ".lua"
        if (!ManifestLoader.isSafeRelativePath(normalized)) return null
        return if (extension.builtIn) {
            runCatching {
                assets.open("${extension.assetPrefix}/$normalized").bufferedReader().use { it.readText() }
            }.getOrNull()
        } else {
            val dir = extension.directory ?: return null
            val target = File(dir, normalized)
            val canonicalRoot = dir.canonicalPath + File.separator
            if (!target.canonicalPath.startsWith(canonicalRoot) || !target.isFile) null else target.readText()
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

    fun installPackage(bytes: ByteArray, fileName: String): InstallResult {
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
            prefs.edit { putBoolean(enabledKey(manifest.id.value), true) }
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
            )
        }.getOrNull()
    }

    fun uninstall(id: ExtensionId): Boolean {
        val dir = File(rootDir, id.value)
        val removed = !dir.exists() || dir.deleteRecursively()
        if (removed) {
            prefs.edit {
                remove(enabledKey(id.value))
                remove(metaKey(id.value))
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
                    val data = zis.readBytes()
                    total += data.size
                    if (total > MAX_UNPACKED_BYTES || data.size > MAX_FILE_BYTES) return null
                    files[name] = data
                }
            }
        }
        return if (ok.isSuccess) files else null
    }

    private fun enabledKey(id: String): String = "enabled_$id"

    private fun metaKey(id: String): String = "meta_$id"

    companion object {
        private const val PREFS_NAME = "lua_extensions"
        private const val EXTENSIONS_DIR = "extensions"
        private const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
        private const val MAX_UNPACKED_BYTES = 16 * 1024 * 1024
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val MAX_ENTRIES = 256
    }
}
