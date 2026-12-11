package rikka.shizuku.server

import android.content.pm.PackageManager
import rikka.shizuku.server.util.Android17Compat

internal fun resolvePackageSigner(packageName: String, userId: Int): SignerSha256? {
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

internal fun resolveUidSigner(uid: Int, packages: List<String>): SignerSha256? {
    val userId = Uids.userId(uid)
    for (pkg in packages) {
        val signer = resolvePackageSigner(pkg, userId)
        if (signer != null) return signer
    }
    return null
}
