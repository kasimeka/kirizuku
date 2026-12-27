package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.ext.manifest.ExtensionManifest

internal data class PendingExtensionInstall(
    val fileName: String,
    val bytes: ByteArray,
    val manifest: ExtensionManifest,
    val sourceRepo: String? = null,
)
