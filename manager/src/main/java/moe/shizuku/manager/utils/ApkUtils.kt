package moe.shizuku.manager.utils

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import com.reandroid.apk.ApkModule
import com.reandroid.archive.FileInputSource
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ktx.registerNotExportedReceiver
import moe.shizuku.manager.storage.file

const val ORIGINAL_PACKAGE_NAME = "moe.shizuku.privileged.api"

/** Above Google Play's ceiling (2,100,000,000), so the store never offers its version over the stub (#73). */
private const val STUB_VERSION_CODE = Int.MAX_VALUE

private val app = ShizukuApplication.application
private val appContext = ShizukuApplication.appContext

private val builds by lazy {
    File(appContext.cacheDir, "patcher").also {
        val _ = it.deleteRecursively()
        val _ = it.mkdirs()
    }
}

/** A folder of one build's own: two may go on at once. What a build leaves goes with the next start of the app. */
private fun newBuildFolder(): File = Files.createTempDirectory(builds.toPath(), "build").toFile()

fun File.changePackageName(
    newPkgName: String,
    maybeCreateSigningKey: Boolean = false,
    displayName: String? = null,
): File {
    val module = ApkModule.loadApkFile(this)
    val manifest = checkNotNull(module.androidManifest) { "The APK's manifest could not be read" }

    val oldPkgName = checkNotNull(manifest.packageName) { "The APK's manifest has no package name" }

    // Actions, permissions and authorities carry the name too (#86); see [renamePackage] for the order (#94).
    manifest.renamePackage(oldPkgName, newPkgName)

    // After the rewrite, so a typed name beginning with the old package is not rewritten.
    manifest.renameHiddenCopy(displayName)

    ApkSigner.getSigningKey(maybeCreateSigningKey)
    val keystore = ApkSigner.keystoreFile
    val keyInputSource = FileInputSource(keystore, "assets/${keystore.name}")
    module.add(keyInputSource)

    val outFile = File(newBuildFolder(), "signed.apk")
    return module.buildAndSign(outFile)
}

/** Holds [pkgName] while hidden, forwarding to [targetPackage]. Built in [stubApkModule], signed here. */
fun createStubApk(pkgName: String, targetPackage: String): File {
    val outFile = STORED_STUB.file(appContext)

    val dex = appContext.assets.open(STUB_DEX_ASSET).use { it.readBytes() }

    val module =
        stubApkModule(
            dex = dex,
            pkgName = pkgName,
            targetPackage = targetPackage,
            label = "${getAppLabel()} Stub",
            iconReference = R.drawable.ic_launcher,
            versionCode = STUB_VERSION_CODE,
            versionName = getVersionName(),
            targetSdk = app.applicationInfo.targetSdkVersion,
            minSdk = app.applicationInfo.minSdkVersion,
        )

    return module.buildAndSign(outFile, maybeCreateSigningKey = true)
}

private fun ApkModule.buildAndSign(
    outFile: File,
    maybeCreateSigningKey: Boolean = false,
): File {
    val unsignedApk = File(newBuildFolder(), "unsigned.apk")
    writeApk(unsignedApk)

    val key = ApkSigner.getSigningKey(maybeCreateSigningKey)
    ApkSigner.sign(unsignedApk, outFile, key)
    val _ = unsignedApk.delete()

    return outFile
}

fun getAppLabel(): String = app.applicationInfo.loadLabel(appContext.packageManager).toString()

fun getVersionName(): String = appContext.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

fun buildApkFilename(): String {
    val safeLabel = getAppLabel().lowercase().replace("[^a-z0-9._-]".toRegex(), "-")

    return "$safeLabel-${getVersionName()}"
}

/** Throws an [IOException] when the install could not even be asked for; [cb] then hears nothing. */
fun Context.installPackage(
    apk: File,
    cb: (Boolean, String?) -> Unit,
) {
    val installer = appContext.packageManager.packageInstaller

    // Silent where allowed; a refused session is recreated in the asking shape, PENDING_USER_ACTION opens the dialog.
    val sessionId =
        runCatching { installer.createSession(silentSessionParams(apk)) }
            .recoverCatching { installer.createSession(plainSessionParams(apk)) }
            .getOrElse { throw it.asIOException() }
    val answer = installerReceiver(cb)
    runCatching {
            installer.openSession(sessionId).use { session ->
                session.write(apk)
                session.commit(createInstallerPendingIntent(answer).intentSender)
            }
        }
        .onFailure {
            // A session that is only dropped keeps its files until the platform expires it.
            val _ = runCatching { installer.abandonSession(sessionId) }
            val _ = runCatching { unregisterReceiver(answer) }
            throw it.asIOException()
        }
}

private fun Throwable.asIOException(): IOException = this as? IOException ?: IOException(message, this)

private fun PackageInstaller.Session.write(apk: File) =
    apk.inputStream().use { input ->
        openWrite("base.apk", 0, apk.length()).use { output ->
            val _ = input.copyTo(output)
            fsync(output)
        }
    }

/** Silent only for a self update or the installer's own app; update ownership (14+) keeps later ones silent too. */
private fun silentSessionParams(apk: File): PackageInstaller.SessionParams =
    plainSessionParams(apk).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setRequestUpdateOwnership(true)
        }
    }

private fun plainSessionParams(apk: File): PackageInstaller.SessionParams =
    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setSize(apk.length())
    }

/** Clears the "stopped" state, which drops automation apps' broadcasts; the harmless status query is enough. */
fun wakeStub(context: Context, stubPackage: String) {
    val intent =
        Intent("$stubPackage.WATCHDOG_STATUS").setPackage(stubPackage).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)

    val _ = runCatching {
        context.sendOrderedBroadcast(intent, null, null, null, 0, null, null)
    }
}

fun Context.uninstallPackage(
    pkgName: String,
    cb: (Boolean, String?) -> Unit,
) {
    val installer = appContext.packageManager.packageInstaller
    val pendingIntent = createInstallerPendingIntent(installerReceiver(cb))
    installer.uninstall(pkgName, pendingIntent.intentSender)
}

/** Of one request, whose answers alone it hears. */
private fun installerReceiver(onResult: (Boolean, String?) -> Unit) =
    object : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmationIntent =
                        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    if (confirmationIntent != null) {
                        context.startActivity(confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }

                else -> {
                    val isSuccess = (status == PackageInstaller.STATUS_SUCCESS)
                    context.unregisterReceiver(this)
                    onResult(isSuccess, msg)
                }
            }
        }
    }

private val installerRequests = AtomicInteger()

private fun Context.createInstallerPendingIntent(answer: BroadcastReceiver): PendingIntent {
    val request = installerRequests.incrementAndGet()
    val installerAction = "${app.packageName}.INSTALLER_RESULT.$request"
    val filter =
        IntentFilter().apply {
            addAction(installerAction)
        }
    registerNotExportedReceiver(
        answer,
        filter,
        broadcastPermission = "moe.shizuku.manager.permission.MANAGER",
    )

    val callbackIntent =
        Intent(installerAction).apply {
            setPackage(app.packageName)
        }

    val flags =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    return PendingIntent.getBroadcast(
        this,
        request,
        callbackIntent,
        flags,
    )
}
