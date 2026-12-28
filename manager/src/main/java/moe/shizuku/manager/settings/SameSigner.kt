package moe.shizuku.manager.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.net.toUri
import java.security.MessageDigest

/** Whether [packageName] is installed and signed with the key that this app is signed with. */
internal fun Context.hasSameSigner(packageName: String): Boolean =
    packageManager.checkSignatures(this.packageName, packageName) == PackageManager.SIGNATURE_MATCH

fun Context.askToUninstall(packageName: String) =
    startActivity(Intent(Intent.ACTION_DELETE, "package:$packageName".toUri()))

/** The same of an APK that is not installed, from its archive info with `GET_SIGNING_CERTIFICATES`. */
internal fun Context.isSignedLike(apk: PackageInfo): Boolean {
    val own = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signers()
    return own.isNotEmpty() && own == apk.signers()
}

private fun PackageInfo.signers(): Set<String> =
    signingInfo?.apkContentsSigners.orEmpty().mapTo(mutableSetOf()) { signer ->
        MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
    }
