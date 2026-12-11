package rikka.shizuku.server

import android.content.pm.PackageManager
import rikka.shizuku.server.util.Android17Compat

internal fun resolvePackageSigner(packageName: String, userId: Int): SignerSha256? =
    resolvePackageSignerChecked(packageName, userId, expectedUid = null)

/** Resolves [packageName]'s signer only if the installed package currently owns [expectedUid]. */
internal fun resolvePackageSignerForUid(packageName: String, expectedUid: Int): SignerSha256? =
    resolvePackageSignerChecked(packageName, Uids.userId(expectedUid), expectedUid = expectedUid)

internal fun resolveUidSigner(uid: Int, packages: List<String>): SignerSha256? {
    for (pkg in packages) {
        val signer = resolvePackageSignerForUid(pkg, uid)
        if (signer != null) return signer
    }
    return null
}

private fun resolvePackageSignerChecked(packageName: String, userId: Int, expectedUid: Int?): SignerSha256? {
    val pi =
        try {
            Android17Compat.getPackageInfo(
                packageName,
                PackageManager.GET_SIGNING_CERTIFICATES.toLong(),
                userId,
            )
        } catch (
            // Any failure reading package signatures fails closed.
            @Suppress("TooGenericExceptionCaught") _: Throwable) {
            null
        } ?: return null
    if (expectedUid != null && pi.applicationInfo?.uid != expectedUid) return null
    val signingInfo = pi.signingInfo
    val signers =
        if (signingInfo != null) {
            signingInfo.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            pi.signatures?.map { it.toByteArray() }.orEmpty()
        }
    return computePackageSignerSha256(signers)
}
