package moe.shizuku.manager.ext.api

import android.content.Context
import androidx.core.net.toUri
import java.io.IOException
import java.io.InputStream
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.files.FileJobRunner
import moe.shizuku.manager.files.FileSearches
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.toolbox.files.PrivilegedFileProvider
import moe.shizuku.manager.toolbox.files.mimeOf
import moe.shizuku.manager.toolbox.files.openFileWith
import moe.shizuku.manager.toolbox.files.shareUris
import moe.shizuku.manager.utils.WithoutRoot

/** Everything behind `kiri.<namespace>`. A new namespace is listed here and in [ApiContract]. */
internal fun publicApi(app: Context): List<ApiNamespace> =
    listOf(
            accessApi(app),
            accessibilityApi(app),
            activitiesApi(app),
            apksApi(app),
            appApi(app),
            appLogApi(app),
            appOpsApi(),
            appsApi(app),
            authApi(app),
            autostartApi(),
            clipboardApi(app),
            deviceApi(),
            displayApi(),
            filesApi(FilesBackend, FileJobRunner.onDevice, FileSearches.onDevice, DeviceFileHandover(app)),
            firewallApi(app),
            forceDarkApi(app),
            foregroundApi(app),
            galleryApi(app),
            installerApi(app),
            lockdownApi(app),
            logcatApi(app),
            monetApi(app),
            networkHoldApi(app),
            notificationsApi(app),
            pinsApi(),
            powerApi(),
            prefsApi(app),
            profilesApi(app),
            quickTilesApi(app),
            ringerApi(app),
            rotationApi(app),
            screenshotApi(app),
            settingsApi(app),
            shellApi(app),
            shortcutsApi(app),
            storageApi(app),
            thermalApi(),
            trialApi(app),
            wifiApi(app),
        )
        .map { it.atItsLevel() }

/** What the user allowed over ADB is not done by root, should a server that runs as root come during the call. */
internal fun ApiNamespace.atItsLevel(): ApiNamespace =
    ApiNamespace(
        name,
        handlers.mapValues { (_, handler) ->
            { WithoutRoot.hold(context.level != PermissionLevel.ROOT) { handler() } }
        },
        followers,
        needs,
        checks,
    )

private class DeviceFileHandover(private val app: Context) : FileHandover {
    private val installer = AppManager.ID

    override fun access(): FilesBackend.Mode = FilesBackend.mode()

    override fun openWith(path: String, name: String, mimeType: String?, chooser: Boolean): Boolean =
        openFileWith(app, path, name, mimeType ?: mimeOf(name), chooser)

    override fun share(paths: List<String>) =
        shareUris(app, paths.map { PrivilegedFileProvider.uriOf(app, it, mimeOf(it.substringAfterLast('/'))) })

    override fun open(uri: String): InputStream =
        app.contentResolver.openInputStream(uri.toUri()) ?: throw IOException("the other app gave no file")

    override fun hasInstaller(): Boolean = ExtensionHost.find(installer, app)?.enabled == true
}
