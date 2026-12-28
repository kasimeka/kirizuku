package rikka.shizuku.server

import java.security.MessageDigest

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

fun computeCertSha256(derBytes: ByteArray): SignerSha256 =
    SignerSha256(MessageDigest.getInstance("SHA-256").digest(derBytes).toHexString())

/**
 * Deterministic digest for an APK's current signing certificates: for a single signer, equals [computeCertSha256]; for
 * multi-signer APKs, hashes the sorted per-cert digests so ordering cannot cause false mismatches.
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

/** What a saved grant is worth, by the signer it was given to and the app's own signer now. */
sealed interface SavedGrant {
    data object Holds : SavedGrant

    /**
     * Saved by a server that keeps no signers, as the official one's are: [signer] is the one it holds for from here.
     */
    data class Adopt(val signer: SignerSha256) : SavedGrant

    /** The app's signer cannot be read now: nothing may be used on the strength of it, and nothing is taken away. */
    data object Unknown : SavedGrant

    /** Ended outside of the record, which then says nothing. */
    data object TakenBack : SavedGrant

    /** Another app than the one that was allowed. */
    data object Void : SavedGrant
}

fun checkSavedGrant(pinned: SignerSha256?, actual: SignerSha256?): SavedGrant =
    when (verifyPinnedSigner(pinned, actual)) {
        SignerCheck.Match -> SavedGrant.Holds
        SignerCheck.MissingPinned -> actual?.let(SavedGrant::Adopt) ?: SavedGrant.Unknown
        SignerCheck.MissingActual -> SavedGrant.Unknown
        is SignerCheck.Mismatch -> SavedGrant.Void
    }

/**
 * An app's saved grant. One without a signer is the official server's, whose rule is that the platform's permission
 * decides: taken away in Android's settings, it is over. [isHeld] is null when that cannot be told.
 */
fun checkAppGrant(pinned: SignerSha256?, actual: SignerSha256?, isHeld: () -> Boolean?): SavedGrant {
    val saved = checkSavedGrant(pinned, actual)
    if (saved !is SavedGrant.Adopt) return saved
    return when (isHeld()) {
        true -> saved
        false -> SavedGrant.TakenBack
        null -> SavedGrant.Unknown
    }
}

private fun isLowerHex(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f'
