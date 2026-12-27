package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.files.FileJobRunner
import moe.shizuku.manager.files.FileSearches
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.toolbox.files.mimeOf
import moe.shizuku.manager.toolbox.files.openFileWith

/** Everything behind `kiri.<namespace>`. A new namespace is listed here and in [ApiContract]. */
internal fun publicApi(app: Context): List<ApiNamespace> =
    listOf(
        accessibilityApi(app),
        activitiesApi(app),
        apksApi(app),
        appApi(app),
        appLogApi(app),
        appOpsApi(),
        appsApi(app),
        autostartApi(),
        clipboardApi(app),
        deviceApi(),
        displayApi(),
        filesApi(FilesBackend, FileJobRunner.onDevice, FileSearches.onDevice, DeviceFileHandover(app)),
        firewallApi(app),
        forceDarkApi(app),
        installerApi(app),
        logcatApi(app),
        monetApi(app),
        notificationsApi(app),
        pinsApi(),
        powerApi(),
        prefsApi(app),
        quickTilesApi(app),
        ringerApi(app),
        rotationApi(app),
        screenshotApi(app),
        shellApi(app),
        shortcutsApi(app),
        thermalApi(),
        wifiApi(app),
    )

private class DeviceFileHandover(private val app: Context) : FileHandover {
    private val installer = requireNotNull(ExtensionId.parse("install"))

    override fun access(): FilesBackend.Mode = FilesBackend.mode()

    override fun openWith(path: String, name: String, mimeType: String?, chooser: Boolean): Boolean =
        openFileWith(app, path, name, mimeType ?: mimeOf(name), chooser)

    override fun hasInstaller(): Boolean = ExtensionHost.store(app).isEnabled(installer)
}
