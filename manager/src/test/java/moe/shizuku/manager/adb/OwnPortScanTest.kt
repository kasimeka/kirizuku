package moe.shizuku.manager.adb

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_STLS_VERSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnPortScanTest {

    /** Answers one greeting with [reply], or hangs up when there is none. */
    private fun listening(reply: AdbMessage?): ServerSocket {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val _ = readFrame(DataInputStream(socket.getInputStream()), ByteArray(AdbMessage.HEADER_LENGTH))
                reply?.let { socket.getOutputStream().write(it.toByteArray()) }
            }
        }
        return server
    }

    private fun scan(server: ServerSocket): Int? = runBlocking {
        findWirelessPort(server.localPort..server.localPort)
    }

    @Test
    fun `the port that asks for TLS is wireless debugging`() =
        listening(AdbMessage(A_STLS, A_STLS_VERSION, 0)).use { assertEquals(it.localPort, scan(it)) }

    @Test
    fun `adbd's classic port and other programs are passed over`() {
        listening(AdbMessage(A_AUTH, 1, 0, ByteArray(AuthToken.SIZE))).use { assertNull(scan(it)) }
        listening(reply = null).use { assertNull(scan(it)) }
    }

    @Test
    fun `a port where nothing listens is passed over`() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertNull(runBlocking { findWirelessPort(port..port) })
    }
}
