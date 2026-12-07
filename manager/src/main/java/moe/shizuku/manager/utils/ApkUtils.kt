package moe.shizuku.manager.utils

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import com.reandroid.apk.ApkModule
import com.reandroid.archive.FileInputSource
import java.io.File
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ktx.registerNotExportedReceiver

private const val TAG = "ApkUtils"

private inline fun logProgress(message: () -> String) {
    if (BuildConfig.DEBUG) Log.i(TAG, message())
}

const val ORIGINAL_PACKAGE_NAME = "moe.shizuku.privileged.api"

/** Above Google Play's ceiling (2,100,000,000), so the store never offers its version over the stub (#73). */
private const val STUB_VERSION_CODE = Int.MAX_VALUE

private val app = ShizukuApplication.application
private val appContext = ShizukuApplication.appContext

val workDir by lazy {
    File(appContext.cacheDir, "patcher").also {
        it.deleteRecursively()
        it.mkdirs()
    }
}

fun File.changePackageName(
    newPkgName: String,
    maybeCreateSigningKey: Boolean = false,
    displayName: String? = null,
): File {
    logProgress { "Loading APK" }
    val module = ApkModule.loadApkFile(this)
    val manifest = checkNotNull(module.androidManifest) { "The APK's manifest could not be read" }

    logProgress { "Changing package name" }
    val oldPkgName = checkNotNull(manifest.packageName) { "The APK's manifest has no package name" }

    // Actions, permissions and authorities carry the name too (#86); see [renamePackage] for the order (#94).
    logProgress { "Rewriting what the package name is written into" }
    val rewritten = manifest.renamePackage(oldPkgName, newPkgName)
    logProgress { "Rewrote $rewritten manifest values that carried $oldPkgName" }

    // After the rewrite, so a typed name beginning with the old package is not rewritten.
    if (manifest.renameHiddenCopy(displayName)) {
        logProgress { "The copy is called $displayName in the launcher" }
    }

    logProgress { "Inserting signing key" }
    ApkSigner.getSigningKey(maybeCreateSigningKey)
    val keystore = ApkSigner.keystoreFile
    val keyInputSource = FileInputSource(keystore, "assets/${keystore.name}")
    module.add(keyInputSource)

    val outFile = File(workDir, "signed.apk")
    return module.buildAndSign(outFile)
}

/** Holds [pkgName] while hidden, forwarding to [targetPackage]. Built in [stubApkModule], signed here. */
fun createStubApk(pkgName: String, targetPackage: String): File {
    logProgress { "Assembling the stub APK for $targetPackage" }
    val outFile = File(appContext.filesDir, "stub.apk")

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
    logProgress { "Building new APK" }
    val unsignedApk = File(workDir, "unsigned.apk")
    writeApk(unsignedApk)

    logProgress { "Signing APK" }
    val key = ApkSigner.getSigningKey(maybeCreateSigningKey)
    ApkSigner.sign(unsignedApk, outFile, key)

    return outFile
}

fun getAppLabel(): String = app.applicationInfo.loadLabel(appContext.packageManager).toString()

fun getVersionName(): String = appContext.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

fun buildApkFilename(): String {
    val safeLabel = getAppLabel().lowercase().replace("[^a-z0-9._-]".toRegex(), "-")

    return "$safeLabel-${getVersionName()}"
}

fun Context.installPackage(
    apk: File,
    cb: (Boolean, String?) -> Unit,
) {
    val installer = appContext.packageManager.packageInstaller

    // Silent where allowed; a refused session is recreated in the asking shape, PENDING_USER_ACTION opens the dialog.
    val sessionId =
        runCatching { installer.createSession(silentSessionParams(apk)) }
            .getOrElse { installer.createSession(plainSessionParams(apk)) }
    val session = installer.openSession(sessionId)

    apk.inputStream().use { input ->
        session.openWrite("base.apk", 0, apk.length()).use { output ->
            input.copyTo(output)
            session.fsync(output)
        }
    }

    val pendingIntent = createInstallerPendingIntent(sessionId, cb)

    session.commit(pendingIntent.intentSender)
    session.close()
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

    runCatching {
        context.sendOrderedBroadcast(intent, null, null, null, 0, null, null)
    }
}

fun Context.uninstallPackage(
    pkgName: String,
    cb: (Boolean, String?) -> Unit,
) {
    val installer = appContext.packageManager.packageInstaller
    val pendingIntent = createInstallerPendingIntent(0, cb)
    installer.uninstall(pkgName, pendingIntent.intentSender)
}

private var callback: ((Boolean, String?) -> Unit)? = null

private val installerReceiver =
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
                    callback?.invoke(isSuccess, msg)
                    context.unregisterReceiver(this)
                }
            }
        }
    }

private fun Context.createInstallerPendingIntent(
    sessionId: Int,
    cb: (Boolean, String?) -> Unit,
): PendingIntent {
    callback = cb

    val installerAction = "${app.packageName}.INSTALLER_RESULT"
    val filter =
        IntentFilter().apply {
            addAction(installerAction)
        }
    registerNotExportedReceiver(
        installerReceiver,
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
        sessionId,
        callbackIntent,
        flags,
    )
}
