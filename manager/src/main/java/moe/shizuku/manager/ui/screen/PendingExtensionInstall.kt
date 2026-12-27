package moe.shizuku.manager.ui.screen

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ext.app.ExtensionAppPart
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.server.ServerEvents
import moe.shizuku.manager.ext.store.DownloadedPackage
import moe.shizuku.manager.ext.store.ExtensionCatalog
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionPackage
import moe.shizuku.manager.ext.store.InstallResult

/** A package that was read and can be installed. */
internal class PendingExtensionInstall(
    private val content: DownloadedPackage,
    val manifest: ExtensionManifest,
) {
    /** Installs what the user agreed to in [CapabilityReviewDialog], with the [parts] of its app that they chose. */
    suspend fun install(context: Context, parts: Set<ExtensionAppPart>): InstallResult {
        val result = install(context)
        if (result is InstallResult.Ok && result.manifest.app != null) {
            chooseExtensionApp(context, result.manifest, parts)
        }
        return result
    }

    /** Installs a version that asks for no more than the installed one, whose app stays as it is. */
    suspend fun install(context: Context): InstallResult =
        withContext(Dispatchers.IO) {
            ExtensionHost.store(context).installPackage(content.bytes, content.fileName, content.track).also {
                if (it is InstallResult.Ok) ServerEvents.turnedOn(it.manifest.id)
            }
        }

    sealed interface Read {
        data class Ready(val install: PendingExtensionInstall) : Read

        data class Failed(val reason: String) : Read
    }

    companion object {
        suspend fun read(context: Context, content: DownloadedPackage): Read =
            withContext(Dispatchers.IO) {
                when (val inspected = ExtensionHost.store(context).inspectPackage(content.bytes, content.fileName)) {
                    is ManifestResult.Ok -> Read.Ready(PendingExtensionInstall(content, inspected.manifest))
                    is ManifestResult.Err -> Read.Failed(inspected.reason)
                }
            }

        suspend fun download(context: Context, source: ExtensionPackage): Read =
            when (val content = ExtensionCatalog.download(source)) {
                null -> Read.Failed("download failed")
                else -> read(context, content)
            }
    }
}
