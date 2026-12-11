package moe.shizuku.manager.adb

import com.android.org.conscrypt.Conscrypt
import java.io.Closeable
import android.net.ssl.SSLSockets
import android.os.Build
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket
import moe.shizuku.manager.log.AdbEvent
import moe.shizuku.manager.log.Log

private const val CURRENT_KEY_HEADER_VERSION = 1.toByte()
private const val MIN_SUPPORTED_KEY_HEADER_VERSION = 1.toByte()
private const val MAX_SUPPORTED_KEY_HEADER_VERSION = 1.toByte()
private const val MAX_PEER_INFO_SIZE = 8192
private const val MAX_PAYLOAD_SIZE = MAX_PEER_INFO_SIZE * 2

private const val EXPORTED_KEY_LABEL = "adb-label\u0000"
private const val EXPORTED_KEY_SIZE = 64

private const val PAIRING_PACKET_HEADER_SIZE = 6

private const val PEER_INFO_ADB_RSA_PUB_KEY = 0.toByte()

private class PeerInfo(private val type: Byte, data: ByteArray) {

    private val data = ByteArray(MAX_PEER_INFO_SIZE - 1)

    init {
        data.copyInto(this.data, 0, 0, data.size.coerceAtMost(MAX_PEER_INFO_SIZE - 1))
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(type)
            put(data)
        }
    }

    override fun toString(): String = "PeerInfo(${toStringShort()})"

    fun toStringShort(): String = "type=$type, data=${data.contentToString()}"

    companion object {

        fun readFrom(buffer: ByteBuffer): PeerInfo {
            val type = buffer.get()
            val data = ByteArray(MAX_PEER_INFO_SIZE - 1)
            buffer.get(data)
            return PeerInfo(type, data)
        }
    }
}

private class PairingPacketHeader(private val version: Byte, val type: Byte, val payload: Int) {

    enum class Type(val value: Byte) {
        SPAKE2_MSG(0.toByte()),
        PEER_INFO(1.toByte()),
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.run {
            put(version)
            put(type)
            putInt(payload)
        }
    }

    /** What makes this header unusable, or null when it is a header this client can read on from. */
    fun problem(): String? =
        when {
            version !in MIN_SUPPORTED_KEY_HEADER_VERSION..MAX_SUPPORTED_KEY_HEADER_VERSION ->
                "PairingPacketHeader version mismatch (us=$CURRENT_KEY_HEADER_VERSION them=$version)"
            type != Type.SPAKE2_MSG.value && type != Type.PEER_INFO.value -> "Unknown PairingPacket type=$type"
            payload !in 1..MAX_PAYLOAD_SIZE -> "header payload not within a safe payload size (size=$payload)"
            else -> null
        }

    override fun toString(): String = "PairingPacketHeader(${toStringShort()})"

    fun toStringShort(): String = "version=${version.toInt()}, type=${type.toInt()}, payload=$payload"

    companion object {

        fun readFrom(buffer: ByteBuffer): PairingPacketHeader? {
            val header = PairingPacketHeader(buffer.get(), buffer.get(), buffer.int)
            if (header.problem() != null) {
                Log.event(AdbEvent(PAIRING_HEADER_INVALID))
                return null
            }
            return header
        }
    }
}

private class PairingContext private constructor(private val nativePtr: Long) {

    val msg: ByteArray = nativeMsg(nativePtr)

    fun initCipher(theirMsg: ByteArray) = nativeInitCipher(nativePtr, theirMsg)

    fun encrypt(input: ByteArray) = nativeEncrypt(nativePtr, input)

    fun decrypt(input: ByteArray) = nativeDecrypt(nativePtr, input)

    fun destroy() = nativeDestroy(nativePtr)

    private external fun nativeMsg(nativePtr: Long): ByteArray

    private external fun nativeInitCipher(nativePtr: Long, theirMsg: ByteArray): Boolean

    private external fun nativeEncrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDecrypt(nativePtr: Long, inbuf: ByteArray): ByteArray?

    private external fun nativeDestroy(nativePtr: Long)

    companion object {

        fun create(password: ByteArray): PairingContext? {
            val nativePtr = nativeConstructor(true, password)
            return if (nativePtr != 0L) PairingContext(nativePtr) else null
        }

        @JvmStatic private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    }
}

class AdbPairingClient(
    private val host: String,
    private val port: Int,
    private val pairCode: String,
    private val key: AdbKey,
) : Closeable {

    private var socket: Socket? = null
    private var sslSocket: SSLSocket? = null
    private lateinit var inputStream: DataInputStream
    private lateinit var outputStream: DataOutputStream

    private val peerInfo = PeerInfo(PEER_INFO_ADB_RSA_PUB_KEY, key.adbPublicKey)

    /** The native context's lifecycle; read and written only under [lock], with every native call. */
    private sealed interface ContextState {
        data object Unbuilt : ContextState

        class Built(val context: PairingContext) : ContextState

        data object Closed : ContextState
    }

    private val lock = Any()
    private var contextState: ContextState = Unbuilt

    /** Once per client: [close] it afterwards, which frees the native context. */
    fun start(): Boolean {
        setupTlsConnection()
        return doExchangeMsgs() && doExchangePeerInfo()
    }

    private fun setupTlsConnection() {
        val socket = Socket(host, port)
        this.socket = socket
        socket.tcpNoDelay = true

        val sslSocket = key.sslContext.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        this.sslSocket = sslSocket
        sslSocket.startHandshake()

        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val keyMaterial = exportKeyingMaterial(sslSocket)
        val code = pairCode.toByteArray()
        val password = code + keyMaterial
        try {
            buildContext(password)
        } finally {
            code.fill(0)
            keyMaterial.fill(0)
            password.fill(0)
        }
    }

    private fun exportKeyingMaterial(sslSocket: SSLSocket): ByteArray {
        val exported =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SSLSockets.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
            } else {
                Conscrypt.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
            }
        return exported ?: throw IOException("TLS keying material export returned null")
    }

    /** Under [close]'s lock: a close during the build waits for it, then destroys what it built. */
    private fun buildContext(password: ByteArray) =
        synchronized(lock) {
            contextState =
                when (contextState) {
                    Unbuilt ->
                        ContextState.Built(
                            checkNotNull(PairingContext.create(password)) { "Unable to create PairingContext." }
                        )
                    Closed -> throw IOException("the pairing was closed before it began")
                    is Built -> error("a pairing client is started once")
                }
        }

    /** [block] under the lock, so [close] cannot free the context while a native call uses it. */
    private fun <T> withPairingContext(block: (PairingContext) -> T): T =
        synchronized(lock) {
            when (val state = contextState) {
                is Built -> block(state.context)
                Unbuilt,
                Closed -> throw IOException("the pairing is not running")
            }
        }

    private fun createHeader(type: PairingPacketHeader.Type, payloadSize: Int): PairingPacketHeader =
        PairingPacketHeader(CURRENT_KEY_HEADER_VERSION, type.value, payloadSize)

    private fun readHeader(): PairingPacketHeader? {
        val bytes = ByteArray(PAIRING_PACKET_HEADER_SIZE)
        inputStream.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return PairingPacketHeader.readFrom(buffer)
    }

    private fun writeHeader(header: PairingPacketHeader, payload: ByteArray) {
        val buffer = ByteBuffer.allocate(PAIRING_PACKET_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        header.writeTo(buffer)

        outputStream.write(buffer.array())
        outputStream.write(payload)
    }

    /** The payload of the next packet, or null when its header is unusable or not of the [expected] type. */
    private fun readPayload(expected: PairingPacketHeader.Type): ByteArray? {
        val header = readHeader()?.takeIf { it.type == expected.value } ?: return null
        return ByteArray(header.payload).also { inputStream.readFully(it) }
    }

    private fun doExchangeMsgs(): Boolean {
        val ourMessage = withPairingContext { it.msg }
        writeHeader(createHeader(SPAKE2_MSG, ourMessage.size), ourMessage)
        val theirMessage = readPayload(SPAKE2_MSG) ?: return false
        return withPairingContext { it.initCipher(theirMessage) }
    }

    private fun doExchangePeerInfo(): Boolean {
        val ourInfo = withPairingContext { it.encrypt(peerInfoBytes()) } ?: return false
        writeHeader(createHeader(PEER_INFO, ourInfo.size), ourInfo)

        val decrypted =
            readPayload(PEER_INFO)?.let { payload ->
                withPairingContext { it.decrypt(payload) } ?: throw AdbInvalidPairingCodeException()
            } ?: return false
        val valid = decrypted.size == MAX_PEER_INFO_SIZE
        if (!valid) Log.event(AdbEvent(PEER_INFO_TOO_LARGE))
        return valid
    }

    private fun peerInfoBytes(): ByteArray =
        ByteBuffer.allocate(MAX_PEER_INFO_SIZE).order(ByteOrder.BIG_ENDIAN).also(peerInfo::writeTo).array()

    /**
     * Closes the TLS socket, which closes the socket under it, and frees the native pairing state once; safe from any
     * thread and at any point, a pairing still being set up included.
     */
    override fun close() {
        sslSocket?.let(::closeQuietly)
        socket?.let(::closeQuietly)
        synchronized(lock) {
            when (val state = contextState) {
                is Built -> state.context.destroy()
                Unbuilt,
                Closed -> Unit
            }
            contextState = Closed
        }
    }

    private companion object {
        init {
            System.loadLibrary("adb")
        }
    }
}
