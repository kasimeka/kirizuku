package moe.shizuku.manager.manage

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * The format of the app this was ported from, so files interchange: a JSON array of `{ssid, security[], password}`,
 * optionally gzipped, optionally in a password container (format byte, salt, IV, ciphertext). No key is stored.
 */
object WifiBackup {

    data class Network(
        val ssid: String,
        val password: String,
        val security: String,
        val hidden: Boolean = false,
        val autojoin: Boolean = true,
    )

    enum class Format {
        PLAIN,
        COMPRESSED,
    }

    /** From the first bytes, not the name. */
    enum class Kind {
        TEXT,
        GZIP,
        ENCRYPTED,
        UNKNOWN,
    }

    sealed interface Decoded {
        data class Networks(val networks: List<Network>) : Decoded

        object NeedsPassword : Decoded

        object Failed : Decoded
    }

    private const val SPACE = ' '.code.toByte()
    private const val TAB = '\t'.code.toByte()
    private const val NEWLINE = '\n'.code.toByte()
    private const val RETURN = '\r'.code.toByte()
    private const val OPEN_BRACKET = '['.code.toByte()
    private const val OPEN_BRACE = '{'.code.toByte()

    fun kind(bytes: ByteArray): Kind =
        when {
            bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() -> Kind.GZIP
            bytes
                .firstOrNull { it != SPACE && it != TAB && it != NEWLINE && it != RETURN }
                ?.let { it == OPEN_BRACKET || it == OPEN_BRACE } == true -> Kind.TEXT

            // The full minimum size, so any file starting with 0 is not taken for one.
            bytes.size >= WifiBackupCipher.MIN_CONTAINER_BYTES && bytes[0].toInt() in 0 until Format.entries.size ->
                Kind.ENCRYPTED

            else -> Kind.UNKNOWN
        }

    fun encode(networks: List<Network>, format: Format, password: String?): ByteArray {
        val body =
            when (format) {
                Format.PLAIN -> text(networks).toByteArray(Charsets.UTF_8)
                Format.COMPRESSED -> gzip(text(networks).toByteArray(Charsets.UTF_8))
            }

        return if (password.isNullOrEmpty()) body else WifiBackupCipher.encrypt(body, password, format)
    }

    fun decode(bytes: ByteArray, password: String?): Decoded =
        when (kind(bytes)) {
            Kind.UNKNOWN -> Decoded.Failed
            Kind.ENCRYPTED -> decodeEncrypted(bytes, password)
            Kind.GZIP -> runCatching { gunzip(bytes) }.getOrNull()?.let(::networksOf) ?: Decoded.Failed
            Kind.TEXT -> networksOf(bytes)
        }

    private fun decodeEncrypted(bytes: ByteArray, password: String?): Decoded =
        if (password.isNullOrEmpty()) {
            Decoded.NeedsPassword
        } else {
            WifiBackupCipher.decrypt(bytes, password)?.let { decode(it, password = null) } ?: Decoded.Failed
        }

    private fun networksOf(body: ByteArray): Decoded =
        runCatching { parse(String(body, Charsets.UTF_8)) }.getOrNull()?.let { Decoded.Networks(it) } ?: Decoded.Failed

    fun fileName(format: Format, encrypted: Boolean, stamp: String): String {
        val base =
            when (format) {
                Format.PLAIN -> "json"
                Format.COMPRESSED -> "json.gz"
            }
        return "shizuku-wifi-$stamp.$base" + if (encrypted) ".bin" else ""
    }

    internal fun text(networks: List<Network>): String {
        val array = JSONArray()
        networks.forEach { network ->
            array.put(
                JSONObject().apply {
                    put("ssid", network.ssid)
                    put("security", JSONArray().put(securityName(network.security)))
                    put("password", network.password)
                }
            )
        }
        return array.toString()
    }

    /** A bare array (theirs) or an object with `networks` (ours). */
    internal fun parse(text: String): List<Network> {
        val trimmed = text.trim()
        val array =
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> JSONObject(trimmed).optJSONArray("networks") ?: JSONArray()
            }

        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val ssid = item.optString("ssid").takeIf { it.isNotEmpty() } ?: return@mapNotNull null

            Network(
                ssid = ssid,
                password = item.optString("password"),
                security = securityLabel(item.opt("security")),
                hidden = item.optBoolean("hidden", false),
                autojoin = item.optBoolean("autojoin", true),
            )
        }
    }

    /** A string (ours) or a list (theirs). */
    internal fun securityLabel(value: Any?): String {
        val first =
            when (value) {
                is JSONArray -> value.optString(0)
                is String -> value
                else -> ""
            }

        val name = first.trim().uppercase().ifEmpty { "OPEN" }
        return if (name == "OPEN") "Open" else name
    }

    internal fun securityName(label: String): String = label.trim().uppercase().ifEmpty { "OPEN" }

    private fun gzip(content: ByteArray): ByteArray =
        ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { gzip -> gzip.write(content) }
            out.toByteArray()
        }

    private fun gunzip(content: ByteArray): ByteArray = GZIPInputStream(content.inputStream()).use { it.readBytes() }
}
