package moe.shizuku.manager.utils

import android.content.pm.PackageManager
import com.android.apksig.ApkSigner
import com.android.apksig.KeyConfig
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStore.PrivateKeyEntry
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.storage.file

private val appContext = ShizukuApplication.appContext

object ApkSigner {

    private const val KEY_ALIAS = "key"
    private const val KEY_PASS = "keypass"
    private const val KEYSTORE_PASS = "storepass"

    fun sign(input: File, output: File, key: PrivateKeyEntry) {
        val cert = key.certificate as X509Certificate

        ApkSigner.Builder(
                listOf(
                    ApkSigner.SignerConfig.Builder(
                            "ShizukuSigner",
                            KeyConfig.Jca(key.privateKey),
                            listOf(cert),
                        )
                        .build()
                )
            )
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
    }

    @Synchronized
    fun getSigningKey(createIfNeeded: Boolean): PrivateKeyEntry =
        if (keystoreFile.exists()) {
            loadKey(keystoreFile)
        } else {
            try {
                getSelfSigningKey()
            } catch (e: IOException) {
                if (createIfNeeded) createSigningKey() else throw IllegalStateException("Signing key does not exist", e)
            }
        }

    private fun getSelfSigningKey(): PrivateKeyEntry {
        store(isOwn = true) { output ->
            appContext.assets.open(KEYSTORE_NAME).use { input ->
                val _ = input.copyTo(output)
            }
        }
        return loadKey(keystoreFile)
    }

    private fun createSigningKey(): PrivateKeyEntry {
        val keystoreParameters = generatePrivateKeyAndCert()
        writeKeyStore(keystoreParameters)
        return loadKey(keystoreFile)
    }

    val keystoreFile by lazy {
        STORED_SIGNING_KEY.file(appContext)
    }

    private fun generatePrivateKeyAndCert(): PrivateKeyCertificatePair {
        val keyPair =
            KeyPairGenerator.getInstance("RSA")
                .apply {
                    initialize(2048)
                }
                .generateKeyPair()

        val now = Date()
        val validUntil = Date(now.time + 3650L * 24 * 60 * 60 * 1000)

        val cert =
            SelfSignedX509.generate(
                commonName = "Shizuku",
                serialNumber = BigInteger(63, SecureRandom()).max(BigInteger.ONE),
                notBefore = now,
                notAfter = validUntil,
                publicKey = keyPair.public,
                privateKey = keyPair.private,
            )

        return PrivateKeyCertificatePair(keyPair.private, cert)
    }

    private fun writeKeyStore(pair: PrivateKeyCertificatePair) {
        val ks =
            KeyStore.getInstance("BKS").apply {
                load(null)
                setKeyEntry(
                    KEY_ALIAS,
                    pair.privateKey,
                    KEY_PASS.toCharArray(),
                    arrayOf(pair.certificate),
                )
            }

        store(isOwn = false) { ks.store(it, KEYSTORE_PASS.toCharArray()) }
    }

    /**
     * Beside its place until it is whole, and [isOwn] only if it signed this app: a file that is there is trusted for
     * good.
     */
    private fun store(isOwn: Boolean, write: (OutputStream) -> Unit) {
        val next = File(keystoreFile.parentFile, "${keystoreFile.name}.next")
        next.outputStream().use(write)
        check(!isOwn || loadKey(next).matchesAppCert()) { "Signing key does not match app certificate" }
        if (!next.renameTo(keystoreFile)) throw IOException("could not keep the signing key")
    }

    private fun loadKey(file: File): PrivateKeyEntry {
        val ks =
            KeyStore.getInstance("BKS").apply {
                file.inputStream().use { load(it, KEYSTORE_PASS.toCharArray()) }
            }

        return ks.getEntry(KEY_ALIAS, KeyStore.PasswordProtection(KEY_PASS.toCharArray())) as PrivateKeyEntry
    }

    private data class PrivateKeyCertificatePair(
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
    )

    private fun getAppCertificate(): X509Certificate {
        val info =
            appContext.packageManager.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners ?: emptyArray()
        require(signers.isNotEmpty()) { "No signing certificates found" }

        val certBytes = signers[0].toByteArray()

        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(certBytes.inputStream()) as X509Certificate
    }

    private fun PrivateKeyEntry.matchesAppCert(): Boolean {
        val appCert = getAppCertificate()
        val keyCert = this.certificate as X509Certificate
        return appCert.publicKey.encoded.contentEquals(keyCert.publicKey.encoded)
    }
}
