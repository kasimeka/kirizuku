package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

sealed interface ManifestResult {
    data class Ok(val manifest: ExtensionManifest) : ManifestResult

    data class Err(val reason: String) : ManifestResult
}

/** Loads and validates `manifest.lua` in an isolated 256 KB / 50k-instruction zero-capability VM. */
object ManifestLoader {

    private const val MAX_NAME_LEN = 64
    private const val MAX_VERSION_LEN = 32
    private const val MAX_DESC_LEN = 256
    private const val MAX_CAPS = 32
    private const val DEFAULT_MIN_SDK = 24

    fun load(source: String): ManifestResult {
        val wrapped =
            """
            function __kiri_manifest()
              local m = (function()
            $source
              end)()
              if type(m) == 'table' and type(m.manifest) == 'table' then return m.manifest end
              return m
            end
            """.trimIndent()
        LuaVm(VmLimits.MANIFEST).use { vm ->
            when (val loaded = vm.loadChunk("manifest.lua", wrapped)) {
                is LuaResult.Err -> return ManifestResult.Err(loaded.error.message)
                is LuaResult.Ok -> Unit
            }
            val value =
                when (val called = vm.call("__kiri_manifest")) {
                    is LuaResult.Err -> return ManifestResult.Err(called.error.message)
                    is LuaResult.Ok -> called.value
                }
            return parse(value)
        }
    }

    fun parse(value: LuaValue): ManifestResult {
        val map = value.asMapOrNull() ?: return ManifestResult.Err("manifest must return a table")

        val rawId = map["id"].asStrOrNull() ?: return ManifestResult.Err("manifest.id is required")
        val id = ExtensionId.parse(rawId) ?: return ManifestResult.Err("invalid manifest.id: $rawId")

        val name = map["name"].asStrOrNull()?.trim().orEmpty()
        if (name.isEmpty() || name.length > MAX_NAME_LEN) {
            return ManifestResult.Err("manifest.name must be 1..$MAX_NAME_LEN characters")
        }

        val version = map["version"].asStrOrNull()?.trim().orEmpty()
        if (version.isEmpty() || version.length > MAX_VERSION_LEN) {
            return ManifestResult.Err("manifest.version must be 1..$MAX_VERSION_LEN characters")
        }

        val api = map["api"].asIntOrNull() ?: return ManifestResult.Err("manifest.api is required")
        if (api != ExtensionManifest.CURRENT_API_VERSION) {
            return ManifestResult.Err("unsupported manifest.api: $api (expected ${ExtensionManifest.CURRENT_API_VERSION})")
        }

        val description = map["description"].asStrOrNull()?.trim().orEmpty().take(MAX_DESC_LEN)
        val icon = map["icon"].asStrOrNull()?.trim().takeUnless { it.isNullOrEmpty() } ?: ExtensionManifest.DEFAULT_ICON
        val minSdk = map["min_sdk"].asIntOrNull() ?: DEFAULT_MIN_SDK
        if (minSdk < 1) return ManifestResult.Err("invalid manifest.min_sdk: $minSdk")

        val entry = map["entry"].asStrOrNull()?.trim().takeUnless { it.isNullOrEmpty() } ?: ExtensionManifest.DEFAULT_ENTRY
        if (!isSafeRelativePath(entry)) {
            return ManifestResult.Err("unsafe manifest.entry: $entry")
        }

        val capabilities = parseCapabilities(map["capabilities"])
        val parsedCaps =
            when (capabilities) {
                is CapParse.Err -> return ManifestResult.Err(capabilities.reason)
                is CapParse.Ok -> capabilities.set
            }

        val hasUi = map["has_ui"].asBoolOrNull() ?: true
        val defaultInstalled = map["default_installed"].asBoolOrNull() ?: true
        val hooksMap = map["hooks"].asMapOrNull().orEmpty()
        val hooks =
            ExtensionHooks(
                isSupported = hooksMap["is_supported"].asBoolOrNull() == true,
                isActive = hooksMap["is_active"].asBoolOrNull() == true,
                switch = hooksMap["switch"].asBoolOrNull() == true,
                onServerStart = hooksMap["on_server_start"].asBoolOrNull() == true,
            )

        return ManifestResult.Ok(
            ExtensionManifest(
                id = id,
                name = name,
                version = version,
                description = description,
                icon = icon,
                api = api,
                minSdk = minSdk,
                entry = entry,
                capabilities = parsedCaps,
                hooks = hooks,
                hasUi = hasUi,
                defaultInstalled = defaultInstalled,
            )
        )
    }

    private sealed interface CapParse {
        data class Ok(val set: Set<Capability>) : CapParse

        data class Err(val reason: String) : CapParse
    }

    private fun parseCapabilities(raw: LuaValue?): CapParse {
        if (raw == null || raw is LuaValue.Nil) return CapParse.Ok(emptySet())
        val items = raw.asArrayOrNull() ?: return CapParse.Err("manifest.capabilities must be an array")
        if (items.size > MAX_CAPS) return CapParse.Err("manifest.capabilities exceeds $MAX_CAPS entries")
        val out = LinkedHashSet<Capability>(items.size)
        for (item in items) {
            val id = item.asStrOrNull() ?: return CapParse.Err("capability id must be a string")
            val cap = Capability.fromId(id) ?: return CapParse.Err("unknown capability: $id")
            out.add(cap)
        }
        return CapParse.Ok(out)
    }

    internal fun isSafeRelativePath(path: String): Boolean {
        if (path.startsWith("/") || path.contains("\\") || path.contains('\u0000')) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}
