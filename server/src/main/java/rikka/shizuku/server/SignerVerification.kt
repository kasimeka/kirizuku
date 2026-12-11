package rikka.shizuku.server

import android.content.pm.PackageManager
import java.security.MessageDigest
import rikka.shizuku.server.util.Android17Compat

private const val SHA256_HEX_LENGTH = 64

@JvmInline
value class SignerSha256(val hex: String) {
    init {
        require(hex.length == SHA256_HEX_LENGTH && hex.all(::isLowerHex)) {
            "signer SHA-256 must be 64 lowercase hex characters"
        }
    }

    companion object {
        fun parseOrNull(raw: String?): SignerSha256? {
            if (raw == null || raw.length != SHA256_HEX_LENGTH || !raw.all(::isLowerHex)) return null
            return SignerSha256(raw)
        }
    }
}

sealed interface SignerCheck {
    data object Match : SignerCheck

    data object MissingPinned : SignerCheck

    data object MissingActual : SignerCheck

    data class Mismatch(val expected: SignerSha256, val actual: SignerSha256) : SignerCheck
}

fun computeCertSha256(derBytes: ByteArray): SignerSha256 {
    val digest = MessageDigest.getInstance("SHA-256").digest(derBytes)
    val chars = CharArray(digest.size * 2)
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return SignerSha256(String(chars))
}

/**
 * Deterministic digest for an APK's current signing certificates: for a single signer, equals [computeCertSha256];
 * for multi-signer APKs, hashes the sorted per-cert digests so ordering cannot cause false mismatches.
 */
fun computePackageSignerSha256(certs: List<ByteArray>): SignerSha256? =
    when (certs.size) {
        0 -> null
        1 -> computeCertSha256(certs[0])
        else -> {
            val combined = certs.map { computeCertSha256(it).hex }.sorted().joinToString(":")
            computeCertSha256(combined.toByteArray(Charsets.UTF_8))
        }
    }

/** Strict fail-closed verification: missing pinned or actual signer never matches. */
fun verifyPinnedSigner(pinned: SignerSha256?, actual: SignerSha256?): SignerCheck =
    when {
        pinned == null -> SignerCheck.MissingPinned
        actual == null -> SignerCheck.MissingActual
        MessageDigest.isEqual(
            pinned.hex.toByteArray(Charsets.US_ASCII),
            actual.hex.toByteArray(Charsets.US_ASCII),
        ) -> SignerCheck.Match
        else -> SignerCheck.Mismatch(expected = pinned, actual = actual)
    }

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

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

private fun isLowerHex(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f'
