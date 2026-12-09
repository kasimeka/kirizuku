package moe.shizuku.manager.adb

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import moe.shizuku.manager.adb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import moe.shizuku.manager.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CLSE
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA
import moe.shizuku.manager.adb.AdbProtocol.A_OKAY
import moe.shizuku.manager.adb.AdbProtocol.A_OPEN
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_STLS_VERSION
import moe.shizuku.manager.adb.AdbProtocol.A_VERSION
import moe.shizuku.manager.adb.AdbProtocol.A_WRTE
import moe.shizuku.manager.log.AdbEvent
import moe.shizuku.manager.log.AdbRefusal
import moe.shizuku.manager.log.AdbRefused
import moe.shizuku.manager.log.AdbWhat
import moe.shizuku.manager.log.EndpointKind
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log

private const val CONNECT_TIMEOUT_MS = 5000

/** The id this client gives the one stream it opens per command. */
private const val LOCAL_ID = 1

class AdbClient(private val host: String, private val endpoint: AdbEndpoint, private val key: AdbKey) : Closeable {

    private val socket = Socket()
    private var tlsSocket: SSLSocket? = null

    private lateinit var inputStream: DataInputStream
    private lateinit var outputStream: DataOutputStream

    private val header = ByteArray(AdbMessage.HEADER_LENGTH)

    /**
     * Throws [AdbEndpointRefusedException], after logging it, when the endpoint answers the way its kind never does.
     */
    fun connect() {
        socket.connect(InetSocketAddress(host, endpoint.port.value), CONNECT_TIMEOUT_MS)
        socket.tcpNoDelay = true
        inputStream = DataInputStream(socket.getInputStream())
        outputStream = DataOutputStream(socket.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
        handshake(HandshakeStage.FIRST_REPLY)
    }

    /** At most one reply per stage: every [HandshakeStep.Continue] moves to a later one. */
    private fun handshake(stage: HandshakeStage) {
        when (val step = handshakeStep(endpoint, stage, read())) {
            HandshakeStep.Connected -> Unit
            is HandshakeStep.Refused -> throw refused(step.refusal)
            is HandshakeStep.Continue -> {
                check(step.next > stage) { "the handshake went from $stage back to ${step.next}" }
                perform(step)
                handshake(step.next)
            }
        }
    }

    private fun perform(step: HandshakeStep.Continue) {
        when (step) {
            HandshakeStep.StartTls -> startTls()
            is HandshakeStep.Sign -> write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(step.token))
            HandshakeStep.SendPublicKey -> write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
        }
    }

    private fun startTls() {
        write(A_STLS, A_STLS_VERSION, 0)

        val tls = key.sslContext.socketFactory.createSocket(socket, host, endpoint.port.value, true) as SSLSocket
        tlsSocket = tls
        tls.startHandshake()

        inputStream = DataInputStream(tls.inputStream)
        outputStream = DataOutputStream(tls.outputStream)
    }

    private fun refused(refusal: HandshakeRefusal): AdbEndpointRefusedException {
        Log.event(AdbRefused(endpoint.port.value, endpoint.logged(), refusal.logged()))
        return AdbEndpointRefusedException(endpoint, refusal)
    }

    fun command(cmd: String, listener: ((ByteArray) -> Unit)? = null) {
        write(A_OPEN, LOCAL_ID, 0, cmd)

        val message = read()
        when (message.command) {
            A_OKAY -> relayUntilClosed(listener)
            A_CLSE -> write(A_CLSE, LOCAL_ID, message.arg0)
            else -> error("not A_OKAY or A_CLSE")
        }
    }

    /** Hands each write on the open stream to [listener] until adbd closes the stream. */
    private fun relayUntilClosed(listener: ((ByteArray) -> Unit)?) {
        while (true) {
            val message = read()
            val remoteId = message.arg0
            when (message.command) {
                A_WRTE -> {
                    if (message.data.isNotEmpty()) {
                        listener?.invoke(message.data)
                    }
                    write(A_OKAY, LOCAL_ID, remoteId)
                }
                A_CLSE -> {
                    write(A_CLSE, LOCAL_ID, remoteId)
                    return
                }
                else -> error("not A_WRTE or A_CLSE")
            }
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int) = write(AdbMessage(command, arg0, arg1))

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) = write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        outputStream.write(message.toByteArray())
        outputStream.flush()
    }

    private fun read(): AdbMessage = readFrame(inputStream, header)

    /** Closes the socket, and with it the streams and the TLS layer over it, in the order the connection made them. */
    override fun close() {
        closeQuietly(socket)
        tlsSocket?.let(::closeQuietly)
    }
}

internal fun AdbEndpoint.logged(): EndpointKind =
    if (isWirelessDebugging) EndpointKind.WIRELESS_DEBUGGING else EndpointKind.CLASSIC_TCP

internal fun HandshakeRefusal.logged(): AdbRefusal =
    when (this) {
        HandshakeRefusal.AUTH_ON_WIRELESS -> AdbRefusal.AUTH_ON_WIRELESS
        HandshakeRefusal.CNXN_ON_WIRELESS -> AdbRefusal.CNXN_ON_WIRELESS
        HandshakeRefusal.BAD_TOKEN -> AdbRefusal.BAD_TOKEN
        HandshakeRefusal.UNEXPECTED_REPLY -> AdbRefusal.UNEXPECTED_REPLY
    }

/** Closes [closeable], for a connection being dropped: one that fails to close leaves nothing more to do. */
internal fun closeQuietly(closeable: Closeable) {
    try {
        closeable.close()
    } catch (e: IOException) {
        Log.event(AdbEvent(AdbWhat.CLOSE_FAILED, ErrorClass.of(e)))
    }
}
