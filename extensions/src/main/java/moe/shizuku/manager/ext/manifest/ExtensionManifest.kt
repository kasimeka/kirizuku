package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.cap.Capability

@JvmInline
value class ExtensionId private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")

        fun parse(raw: String): ExtensionId? = if (PATTERN.matches(raw)) ExtensionId(raw) else null
    }
}

data class ExtensionHooks(
    val isSupported: Boolean = false,
    val isActive: Boolean = false,
    val switch: Boolean = false,
    val onServerStart: Boolean = false,
)

data class ExtensionManifest(
    val id: ExtensionId,
    val name: String,
    val version: String,
    val description: String,
    val icon: String,
    val api: Int,
    val minSdk: Int,
    val entry: String,
    val capabilities: Set<Capability>,
    val hooks: ExtensionHooks,
    val hasUi: Boolean = true,
    val defaultInstalled: Boolean = true,
) {
    companion object {
        const val CURRENT_API_VERSION: Int = 1
        const val DEFAULT_ENTRY: String = "init.lua"
        const val DEFAULT_ICON: String = "outlined.extension"
    }
}
