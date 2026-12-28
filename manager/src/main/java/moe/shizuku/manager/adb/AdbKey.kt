package moe.shizuku.manager.adb

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Key
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.InvalidKeySpecException
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.util.Date
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.AdbEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredValue
import moe.shizuku.manager.utils.SelfSignedX509
import rikka.core.ktx.unsafeLazy

/** What to do with a stored key that cannot be read. */
enum class UnreadableKey {
    /** It is what this phone was paired with, and may be read the next time. */
    KEEP,

    /** Pairing makes the new one count, so the old one is not missed. */
    REPLACE,
}

/** Throws an [AdbKeyException] when there is none to be had. */
@Suppress("TooGenericExceptionCaught") // Keystores throw vendor-specific runtime exceptions too.
fun appAdbKey(unreadable: UnreadableKey = KEEP): AdbKey =
    try {
        AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "kirizuku", unreadable)
    } catch (e: Exception) {
        throw AdbKeyException(e)
    }

/** The key that this phone's adbd was paired with, out of the encryption that only this install can undo. */
internal val STORED_ADB_KEY =
    StoredValue(
        "adb_key",
        Keeping.PRIVATE,
        read = {
            try {
                if (PreferenceAdbKeyStore(ShizukuSettings.getPreferences()).get() == null) null else appAdbKey().encoded
            } catch (_: AdbKeyException) {
                // The rest of a backup is worth having without it; the phone is then paired once more.
                null
            }
        },
        write = { appAdbKey(REPLACE).replaceWith(it) },
    )

class AdbKey(private val adbKeyStore: AdbKeyStore, name: String, private val unreadable: UnreadableKey) {

    companion object {

        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ENCRYPTION_KEY_ALIAS = "_adbkey_encryption_key_"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val MODE_KEYSTORE = "keystore"
        private const val MODE_SOFTWARE = "software"
        private const val PREF_ENCRYPTION_MODE = "adbkey_encryption_mode"
        private const val PREF_SOFTWARE_KEY = "adbkey_software_key"

        private const val IV_SIZE_IN_BYTES = 12
        private const val TAG_SIZE_IN_BYTES = 16
        private const val AAD_SIZE_IN_BYTES = 16

        private val KEY_AAD = "adbkey".toByteArray().copyOf(AAD_SIZE_IN_BYTES)

        private const val AES_KEY_BITS = 256

        /** KeyMint under load fails transiently with the same exception. */
        private const val KEYSTORE_ATTEMPTS = 3
        private const val KEYSTORE_RETRY_DELAY_MS = 100L

        /** 2048-01-01, the end of the certificate's validity. */
        private const val CERTIFICATE_NOT_AFTER_MS = 2_461_449_600_000L

        /** PKCS#1 v1.5 padding and SHA-1 DigestInfo before adbd's 20-byte token. */
        private val PADDING: ByteArray = run {
            val blockType = byteArrayOf(0x00, 0x01)
            val separator = byteArrayOf(0x00)
            val digestInfo =
                byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
            val fill = ANDROID_PUBKEY_MODULUS_SIZE - AuthToken.SIZE - digestInfo.size - blockType.size - separator.size
            blockType + ByteArray(fill) { 0xFF.toByte() } + separator + digestInfo
        }
    }

    private val encryptionKey: Key = getOrCreateEncryptionKey()

    private val privateKey: RSAPrivateKey = getOrCreatePrivateKey()
    private val publicKey: RSAPublicKey =
        KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(privateKey.modulus, RSAKeyGenParameterSpec.F4))
            as RSAPublicKey

    private val certificate: X509Certificate =
        SelfSignedX509.generate(
            commonName = "00",
            serialNumber = BigInteger.ONE,
            notBefore = Date(0),
            notAfter = Date(CERTIFICATE_NOT_AFTER_MS),
            publicKey = publicKey,
            privateKey = privateKey,
        )

    val adbPublicKey: ByteArray by unsafeLazy { publicKey.adbEncoded(name) }

    /**
     * The Keystore, or a software key where it cannot make one (OnePlus Nord CE 5G, Android 13). The choice is stored:
     * switching back would make the stored ADB key unreadable and lose the pairing.
     */
    private fun getOrCreateEncryptionKey(): Key {
        if (adbKeyStore.getString(PREF_ENCRYPTION_MODE) == MODE_SOFTWARE) {
            return softwareEncryptionKey()
        }

        val fromKeyStore =
            runCatching { getOrCreateKeyStoreKey() }
                .onFailure {
                    Log.event(AdbEvent(KEY_STORE_UNAVAILABLE, ErrorClass.of(it)))
                    // A software key could not decrypt what is stored, which would then be made anew.
                    if (adbKeyStore.get() != null && unreadable == KEEP) throw it
                }
                .getOrNull()
        if (fromKeyStore != null) {
            adbKeyStore.putString(PREF_ENCRYPTION_MODE, MODE_KEYSTORE)
            return fromKeyStore
        }

        // Before the key is made, in case the process dies in between.
        adbKeyStore.putString(PREF_ENCRYPTION_MODE, MODE_SOFTWARE)
        return softwareEncryptionKey()
    }

    private fun getOrCreateKeyStoreKey(): Key {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)
        return retrying { keyStore.getKey(ENCRYPTION_KEY_ALIAS, null) }
            ?: generateKeyStoreKey(keyStore, KEYSTORE_ATTEMPTS)
    }

    private fun <T> retrying(attempt: () -> T): T {
        repeat(KEYSTORE_ATTEMPTS - 1) {
            runCatching(attempt).onSuccess {
                return it
            }
            Thread.sleep(KEYSTORE_RETRY_DELAY_MS)
        }
        return attempt()
    }

    private tailrec fun generateKeyStoreKey(keyStore: KeyStore, attemptsLeft: Int): Key {
        val generated = runCatching { newKeyStoreKey() }
        val failure = generated.exceptionOrNull() ?: return generated.getOrThrow()
        // An unreadable alias looks absent but blocks generation; it is useless either way.
        val _ = runCatching { keyStore.deleteEntry(ENCRYPTION_KEY_ALIAS) }
        if (attemptsLeft <= 1) throw failure
        Thread.sleep(KEYSTORE_RETRY_DELAY_MS)
        return generateKeyStoreKey(keyStore, attemptsLeft - 1)
    }

    private fun newKeyStoreKey(): Key {
        val parameterSpec =
            KeyGenParameterSpec.Builder(
                    ENCRYPTION_KEY_ALIAS,
                    KeyProperties.PURPOSE_DECRYPT or KeyProperties.PURPOSE_ENCRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_BITS)
        // Some devices report a StrongBox they cannot reach.
        parameterSpec.setIsStrongBoxBacked(false)
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        keyGenerator.init(parameterSpec.build())
        return keyGenerator.generateKey()
    }

    /** Not hardware-backed and stored beside the ciphertext, but the key is still not plain text. */
    private fun softwareEncryptionKey(): Key {
        adbKeyStore.getString(PREF_SOFTWARE_KEY)?.let { stored ->
            return SecretKeySpec(Base64.decode(stored, Base64.NO_WRAP), "AES")
        }

        val bytes = ByteArray(AES_KEY_BITS / Byte.SIZE_BITS)
        SecureRandom().nextBytes(bytes)
        adbKeyStore.putString(PREF_SOFTWARE_KEY, String(Base64.encode(bytes, Base64.NO_WRAP)))
        return SecretKeySpec(bytes, "AES")
    }

    private fun encrypt(plaintext: ByteArray, aad: ByteArray?): ByteArray? {
        if (plaintext.size > Int.MAX_VALUE - IV_SIZE_IN_BYTES - TAG_SIZE_IN_BYTES) {
            return null
        }
        val ciphertext = ByteArray(IV_SIZE_IN_BYTES + plaintext.size + TAG_SIZE_IN_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey)
        cipher.updateAAD(aad)
        cipher.doFinal(plaintext, 0, plaintext.size, ciphertext, IV_SIZE_IN_BYTES)
        System.arraycopy(cipher.iv, 0, ciphertext, 0, IV_SIZE_IN_BYTES)
        return ciphertext
    }

    private fun decrypt(ciphertext: ByteArray, aad: ByteArray?): ByteArray? {
        if (ciphertext.size < IV_SIZE_IN_BYTES + TAG_SIZE_IN_BYTES) {
            return null
        }
        val params = GCMParameterSpec(Byte.SIZE_BITS * TAG_SIZE_IN_BYTES, ciphertext, 0, IV_SIZE_IN_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey, params)
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext, IV_SIZE_IN_BYTES, ciphertext.size - IV_SIZE_IN_BYTES)
    }

    private fun getOrCreatePrivateKey(): RSAPrivateKey {
        return adbKeyStore.get()?.let { readPrivateKey(it, KEY_AAD) } ?: createPrivateKey(KEY_AAD)
    }

    /** Null when it is to be replaced. Keystores throw vendor-specific runtime exceptions too. */
    @Suppress("TooGenericExceptionCaught")
    private fun readPrivateKey(ciphertext: ByteArray, aad: ByteArray): RSAPrivateKey? =
        try {
            val plaintext = retrying { decrypt(ciphertext, aad) }
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(plaintext)) as RSAPrivateKey
        } catch (e: AEADBadTagException) {
            // Encrypted with a key that is gone for good, which no other try brings back.
            if (ShizukuApplication.appContext.isUserUnlockedCompat()) null else unread(e)
        } catch (e: Exception) {
            unread(e)
        }

    private fun unread(e: Exception): RSAPrivateKey? =
        if (unreadable == KEEP) throw IllegalStateException("The ADB key could not be read", e) else null

    internal val encoded: ByteArray
        get() = privateKey.encoded

    /** For the next [AdbKey]; this one stays as it is. False when [encoded] is no key of ours. */
    internal fun replaceWith(encoded: ByteArray): Boolean {
        val key =
            try {
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(encoded)) as RSAPrivateKey
            } catch (_: InvalidKeySpecException) {
                return false
            }
        if (key.modulus.bitLength() != RSA_KEY_BITS) return false
        adbKeyStore.put(encrypt(key.encoded, KEY_AAD) ?: return false)
        return true
    }

    private fun createPrivateKey(aad: ByteArray): RSAPrivateKey {
        val keyPairGenerator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA)
        keyPairGenerator.initialize(RSAKeyGenParameterSpec(RSA_KEY_BITS, RSAKeyGenParameterSpec.F4))
        val privateKey = keyPairGenerator.generateKeyPair().private as RSAPrivateKey
        encrypt(privateKey.encoded, aad)?.let(adbKeyStore::put)
        return privateKey
    }

    internal fun sign(token: AuthToken): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        cipher.update(PADDING)
        return cipher.doFinal(token.copyBytes())
    }

    private val keyManager
        get() =
            object : X509ExtendedKeyManager() {
                private val alias = "key"

                override fun chooseClientAlias(
                    keyTypes: Array<out String>,
                    issuers: Array<out Principal>?,
                    socket: Socket?,
                ): String? = if ("RSA" in keyTypes) alias else null

                override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                    if (alias == this.alias) arrayOf(certificate) else null

                override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) privateKey else null

                override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

                override fun getServerAliases(keyType: String, issuers: Array<out Principal>?): Array<String>? = null

                override fun chooseServerAlias(
                    keyType: String,
                    issuers: Array<out Principal>?,
                    socket: Socket?,
                ): String? = null
            }

    /** Accepts adbd's self-signed certificate: trust is adbd accepting our paired key, as in adb's own client. */
    private val trustManager
        get() =
            @SuppressLint("CustomX509TrustManager")
            object : X509ExtendedTrustManager() {

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    socket: Socket?,
                ) {
                    // Trusted: see trustManager.
                }

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    engine: SSLEngine?,
                ) {
                    // Trusted: see trustManager.
                }

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    // Trusted: see trustManager.
                }

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    socket: Socket?,
                ) {
                    // Trusted: see trustManager.
                }

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    engine: SSLEngine?,
                ) {
                    // Trusted: see trustManager.
                }

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    // Trusted: see trustManager.
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }

    val sslContext: SSLContext by unsafeLazy {
        val sslContext = SSLContext.getInstance("TLSv1.3")
        sslContext.init(arrayOf(keyManager), arrayOf(trustManager), SecureRandom())
        sslContext
    }
}

interface AdbKeyStore {

    fun put(bytes: ByteArray)

    fun get(): ByteArray?

    fun getString(key: String): String?

    fun putString(key: String, value: String)
}

class PreferenceAdbKeyStore(private val preference: SharedPreferences) : AdbKeyStore {

    private val preferenceKey = "adbkey"

    override fun put(bytes: ByteArray) {
        preference.edit { putString(preferenceKey, String(Base64.encode(bytes, Base64.NO_WRAP))) }
    }

    override fun get(): ByteArray? =
        preference.getString(preferenceKey, null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    override fun getString(key: String): String? = preference.getString(key, null)

    override fun putString(key: String, value: String) {
        preference.edit { putString(key, value) }
    }
}

private const val RSA_KEY_BITS = 2048
private const val ANDROID_PUBKEY_MODULUS_SIZE = RSA_KEY_BITS / Byte.SIZE_BITS
private const val ANDROID_PUBKEY_MODULUS_SIZE_WORDS = ANDROID_PUBKEY_MODULUS_SIZE / Int.SIZE_BYTES

/** The size of the RSAPublicKey struct below: three words and two moduli. */
private const val RSA_PUBLIC_KEY_SIZE = 3 * Int.SIZE_BYTES + 2 * ANDROID_PUBKEY_MODULUS_SIZE

private val WORD_MODULUS: BigInteger = BigInteger.ONE.shiftLeft(Int.SIZE_BITS)

private fun BigInteger.toAdbEncoded(): IntArray =
    IntArray(ANDROID_PUBKEY_MODULUS_SIZE_WORDS) { shiftRight(Int.SIZE_BITS * it).toInt() }

internal fun RSAPublicKey.adbEncoded(name: String): ByteArray {
    // https://cs.android.com/android/platform/superproject/+/android-10.0.0_r30:system/core/libcrypto_utils/android_pubkey.c

    /*
    typedef struct RSAPublicKey {
        uint32_t modulus_size_words; // ANDROID_PUBKEY_MODULUS_SIZE
        uint32_t n0inv; // n0inv = -1 / N[0] mod 2^32
        uint8_t modulus[ANDROID_PUBKEY_MODULUS_SIZE];
        uint8_t rr[ANDROID_PUBKEY_MODULUS_SIZE]; // rr = (2^(rsa_size)) ^ 2 mod N
        uint32_t exponent;
    } RSAPublicKey;
    */

    val n0inv = modulus.remainder(WORD_MODULUS).modInverse(WORD_MODULUS).negate()
    val r = BigInteger.ONE.shiftLeft(RSA_KEY_BITS)
    val rr = r.modPow(BigInteger.valueOf(2), modulus)

    val buffer = ByteBuffer.allocate(RSA_PUBLIC_KEY_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(ANDROID_PUBKEY_MODULUS_SIZE_WORDS)
    buffer.putInt(n0inv.toInt())
    modulus.toAdbEncoded().forEach { buffer.putInt(it) }
    rr.toAdbEncoded().forEach { buffer.putInt(it) }
    buffer.putInt(publicExponent.toInt())

    return Base64.encode(buffer.array(), Base64.NO_WRAP) + " $name\u0000".toByteArray()
}
