package moe.shizuku.manager.ext.app

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.api.isShizukuRunning
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.OpenAction
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.toolbox.install.AppInstall
import moe.shizuku.manager.toolbox.install.ShellPackageInstall
import moe.shizuku.manager.utils.ApkSigner
import moe.shizuku.manager.utils.STUB_DEX_ASSET
import moe.shizuku.manager.utils.STUB_TARGET_META_DATA
import moe.shizuku.manager.utils.getAppLabel
import moe.shizuku.manager.utils.installPackage
import moe.shizuku.manager.utils.uninstallPackage

enum class ExtensionAppState {
    ABSENT,
    /** Installed, from another version of the extension's manifest or of this app. */
    OUTDATED,
    INSTALLED,
}

internal sealed interface AppChange {
    data object Done : AppChange

    data class Failed(val reason: String) : AppChange
}

/** Installs and removes the apps that extensions have of their own. Without Shizuku, Android asks the user too. */
internal object ExtensionApps {
    private val HOST_ACTIVITY_CLASS = ExtensionOpenActivity::class.java.name
    private val changing = Mutex()

    fun state(context: Context, manifest: ExtensionManifest): ExtensionAppState {
        val app = manifest.app ?: return ExtensionAppState.ABSENT
        val build = buildOf(context, manifest, app.only(parts(context, manifest)))
        val installed = installedDigest(context, build.packageName) ?: return ExtensionAppState.ABSENT
        return if (installed == build.digest) ExtensionAppState.INSTALLED else ExtensionAppState.OUTDATED
    }

    /** What the user has of the extension's app, none when it is not installed. */
    fun parts(context: Context, manifest: ExtensionManifest): Set<ExtensionAppPart> {
        val app = manifest.app ?: return emptySet()
        return partsOf(context, extensionPackage(context.packageName, manifest.id), app)
    }

    private fun partsOf(context: Context, packageName: String, app: ExtensionApp): Set<ExtensionAppPart> {
        val installed = metaData(context, packageName)?.takeIf { it.containsKey(APP_DIGEST_META_DATA) }
        return when {
            installed == null -> emptySet()
            installed.containsKey(APP_PARTS_META_DATA) ->
                decodeParts(installed.getString(APP_PARTS_META_DATA).orEmpty())
            // One from before the parts were named has all that its manifest had then.
            context.packageManager.getLaunchIntentForPackage(packageName) != null -> app.parts
            else -> setOf(ExtensionAppPart.OPEN_WITH)
        }
    }

    /** What the user answered, now or in the extension's settings; they are not asked again. */
    suspend fun choose(context: Context, manifest: ExtensionManifest, chosen: Set<ExtensionAppPart>): AppChange {
        ExtensionAppPrompt(context).markAsked(manifest.id)
        return set(context, manifest, chosen)
    }

    private suspend fun set(context: Context, manifest: ExtensionManifest, chosen: Set<ExtensionAppPart>): AppChange {
        val app = manifest.app?.only(chosen)
        return if (app == null || app.parts.isEmpty()) {
            remove(context, manifest.id)
        } else {
            install(context, buildOf(context, manifest, app))
        }
    }

    private suspend fun install(context: Context, build: ExtensionAppBuild): AppChange = changing.withLock {
        withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "extension-app").apply { mkdirs() }
            try {
                val apk = signed(context, build, folder)
                when (val first = install(context, apk)) {
                    AppChange.Done -> first
                    is AppChange.Failed ->
                        // One that was signed before this app was reinstalled cannot be updated, only replaced.
                        if (installedDigest(context, build.packageName) == null) {
                            first
                        } else {
                            when (val removal = uninstall(context, build.packageName)) {
                                AppChange.Done -> install(context, apk)
                                is AppChange.Failed -> removal
                            }
                        }
                }
            } finally {
                val _ = folder.deleteRecursively()
            }
        }
    }

    /** Gives [new] what the user has of the app of [old], whose place it took. */
    suspend fun replace(context: Context, old: ExtensionId, new: ExtensionManifest) {
        val app = new.app ?: return
        val had = partsOf(context, extensionPackage(context.packageName, old), app)
        if (had.isEmpty()) return
        if (set(context, new, parts(context, new) + had) == AppChange.Done) {
            val _ = remove(context, old)
        }
    }

    /** Done as well when there is none. */
    suspend fun remove(context: Context, extension: ExtensionId): AppChange = changing.withLock {
        val packageName = extensionPackage(context.packageName, extension)
        if (installedDigest(context, packageName) == null) {
            AppChange.Done
        } else {
            withContext(Dispatchers.IO) { uninstall(context, packageName) }
        }
    }

    /** The activities of the apps whose extension does not take this file, installed or not. */
    fun refusing(context: Context, action: OpenAction, mimeType: String, fileName: String): List<ComponentName> =
        ExtensionHost.store(context)
            .listEffective()
            .map { it.manifest }
            .filter { manifest -> manifest.app?.opens?.none { it.accepts(action, mimeType, fileName) } == true }
            .map { ComponentName(extensionPackage(context.packageName, it.id), EXTENSION_ACTIVITY_CLASS) }

    /**
     * Makes the apps that an earlier install had, rebuilds those whose extension changed, and removes those left by a
     * copy of this app that is gone.
     */
    suspend fun tidy(context: Context, manifests: List<ExtensionManifest>) {
        val prompt = ExtensionAppPrompt(context)
        val wanted = prompt.wanted
        if (wanted.isNotEmpty()) {
            manifests.forEach { manifest ->
                wanted[manifest.id]?.let {
                    val _ = set(context, manifest, it)
                }
            }
            prompt.wanted = emptyMap()
        }
        manifests
            .filter { state(context, it) == ExtensionAppState.OUTDATED }
            .forEach {
                val _ = set(context, it, parts(context, it))
            }
        orphans(context).forEach { packageName ->
            val _ = changing.withLock { withContext(Dispatchers.IO) { uninstall(context, packageName) } }
        }
    }

    // The manifest's <queries> name EXTENSION_APP_ACTION, so every app built here is in the list.
    @SuppressLint("QueryPermissionsNeeded")
    private fun orphans(context: Context): List<String> =
        context.packageManager
            .getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { app ->
                val host = app.metaData?.getString(STUB_TARGET_META_DATA)
                host != null && app.metaData.containsKey(EXTENSION_META_DATA) && !opensExtensions(context, host)
            }
            .map { it.packageName }

    private fun opensExtensions(context: Context, host: String): Boolean =
        try {
            val _ = context.packageManager.getActivityInfo(ComponentName(host, HOST_ACTIVITY_CLASS), 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun buildOf(context: Context, manifest: ExtensionManifest, app: ExtensionApp): ExtensionAppBuild =
        ExtensionAppBuild(
            host = context.packageName,
            extension = manifest.id,
            app = app,
            version = manifest.version,
            noHostMessage = context.getString(R.string.ext_app_no_host, getAppLabel()),
            targetSdk = context.applicationInfo.targetSdkVersion,
            minSdk = context.applicationInfo.minSdkVersion,
        )

    /** Null for a package that is not there or that this app did not build. */
    private fun installedDigest(context: Context, packageName: String): String? =
        metaData(context, packageName)?.getString(APP_DIGEST_META_DATA)

    private fun metaData(context: Context, packageName: String): Bundle? =
        try {
            context.packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    // The colours are only ids here; the app's resources use them from Android 12 on.
    @SuppressLint("InlinedApi")
    private fun signed(context: Context, build: ExtensionAppBuild, folder: File): File {
        val unsigned = File(folder, "unsigned.apk")
        val signed = File(folder, "extension.apk")
        val look =
            IconLook(
                shapePng = iconShapePng(IconRegistry.resolve(build.app.icon)),
                background = android.R.color.system_accent1_100,
                shape = android.R.color.system_accent1_800,
            )
        val dex = context.assets.open(STUB_DEX_ASSET).use { it.readBytes() }
        extensionAppModule(dex, look, build).writeApk(unsigned)
        ApkSigner.sign(unsigned, signed, ApkSigner.getSigningKey(true))
        return signed
    }

    private suspend fun install(context: Context, apk: File): AppChange =
        if (isShizukuRunning()) {
            when (val outcome = ShellPackageInstall.install(apk.path, AppInstall.Options()) {}) {
                is AppInstall.Outcome.Done -> AppChange.Done
                is AppInstall.Outcome.Failed -> AppChange.Failed(outcome.message)
            }
        } else {
            asked { context.installPackage(apk, it) }
        }

    private suspend fun uninstall(context: Context, packageName: String): AppChange =
        if (isShizukuRunning()) {
            val said = PrivilegedFiles.exec("pm uninstall $packageName 2>&1").trim()
            if (said.startsWith("Success")) AppChange.Done else AppChange.Failed(said)
        } else {
            asked { context.uninstallPackage(packageName, it) }
        }

    private suspend fun asked(change: ((Boolean, String?) -> Unit) -> Unit): AppChange =
        suspendCancellableCoroutine { waiting ->
            change { done, message ->
                if (waiting.isActive) {
                    waiting.resume(if (done) AppChange.Done else AppChange.Failed(message ?: "Android refused"))
                }
            }
        }
}
