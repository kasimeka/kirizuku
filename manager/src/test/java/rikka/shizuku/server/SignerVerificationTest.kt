package rikka.shizuku.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SignerVerificationTest {

    private val abcSha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test
    fun `SignerSha256 validates length and lowercase hex`() {
        assertEquals(abcSha256, SignerSha256(abcSha256).hex)
        assertNull(SignerSha256.parseOrNull(null))
        assertNull(SignerSha256.parseOrNull("short"))
        assertNull(SignerSha256.parseOrNull(abcSha256.uppercase()))
        assertNull(SignerSha256.parseOrNull("g".repeat(64)))
        assertThrows(IllegalArgumentException::class.java) { SignerSha256("not-a-sha256") }
    }

    @Test
    fun `computeCertSha256 matches known SHA-256 vector`() {
        assertEquals(SignerSha256(abcSha256), computeCertSha256("abc".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `computePackageSignerSha256 is deterministic and order-independent for multiple signers`() {
        assertNull(computePackageSignerSha256(emptyList()))
        val a = "cert-a".toByteArray(Charsets.US_ASCII)
        val b = "cert-b".toByteArray(Charsets.US_ASCII)
        assertEquals(computeCertSha256(a), computePackageSignerSha256(listOf(a)))
        assertEquals(computePackageSignerSha256(listOf(a, b)), computePackageSignerSha256(listOf(b, a)))
    }

    @Test
    fun `verifyPinnedSigner fails closed on missing or mismatched signers`() {
        val signerA = computeCertSha256("a".toByteArray(Charsets.US_ASCII))
        val signerB = computeCertSha256("b".toByteArray(Charsets.US_ASCII))

        assertEquals(SignerCheck.Match, verifyPinnedSigner(signerA, signerA))
        assertEquals(SignerCheck.MissingPinned, verifyPinnedSigner(null, signerA))
        assertEquals(SignerCheck.MissingActual, verifyPinnedSigner(signerA, null))
        assertEquals(SignerCheck.MissingPinned, verifyPinnedSigner(null, null))
        assertEquals(SignerCheck.Mismatch(signerA, signerB), verifyPinnedSigner(signerA, signerB))
    }

    @Test
    fun `a grant saved by the official server holds, for the signer the app has now`() {
        val signer = computeCertSha256("a".toByteArray(Charsets.US_ASCII))
        val saved =
            ShizukuConfig.fromJson(
                    """{"version":2,"packages":[{"uid":10234,"flags":2,"packages":["org.example.app"]}]}"""
                )
                .packages
                .single()

        assertEquals(ShizukuConfig.PackageEntry(10234, listOf("org.example.app"), Decision.Allowed(null)), saved)
        assertEquals(SavedGrant.Adopt(signer), checkSavedGrant(pinned = null, signer))
    }

    @Test
    fun `a grant of the official server holds only while the platform's does`() {
        val signer = computeCertSha256("a".toByteArray(Charsets.US_ASCII))

        assertEquals(SavedGrant.Adopt(signer), checkAppGrant(pinned = null, signer) { true })
        assertEquals(SavedGrant.TakenBack, checkAppGrant(pinned = null, signer) { false })
        assertEquals(SavedGrant.Unknown, checkAppGrant(pinned = null, signer) { null })
        assertEquals(
            "a record of ours outranks the platform",
            SavedGrant.Holds,
            checkAppGrant(signer, signer) { false },
        )
    }

    @Test
    fun `a signer that cannot be read takes nothing away, and another one does`() {
        val signerA = computeCertSha256("a".toByteArray(Charsets.US_ASCII))
        val signerB = computeCertSha256("b".toByteArray(Charsets.US_ASCII))

        assertEquals(SavedGrant.Holds, checkSavedGrant(signerA, signerA))
        assertEquals(SavedGrant.Unknown, checkSavedGrant(signerA, null))
        assertEquals(SavedGrant.Unknown, checkSavedGrant(null, null))
        assertEquals(SavedGrant.Void, checkSavedGrant(signerA, signerB))
    }
}
