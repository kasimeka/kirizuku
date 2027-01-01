package moe.shizuku.manager.adb

import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_STLS_VERSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnPortScanTest {
    private companion object {
        /** Each byte comes within the limit, and the first four together do not. */
        const val SLOW_BYTE_MS = 400L
    }

    /** Answers one greeting with [reply], or hangs up when there is none. */
    private fun listening(reply: AdbMessage?, port: Int = 0): ServerSocket {
        val server = ServerSocket(port, 1, InetAddress.getLoopbackAddress())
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
    fun `a program that answers a byte at a time holds nothing up`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { slow ->
            thread(isDaemon = true) {
                val _ = runCatching {
                    slow.accept().use { socket ->
                        AdbMessage(A_STLS, A_STLS_VERSION, 0).toByteArray().forEach {
                            Thread.sleep(SLOW_BYTE_MS)
                            socket.getOutputStream().write(it.toInt())
                        }
                    }
                }
            }
            assertNull(scan(slow))
        }
    }

    @Test
    fun `a port that was tried already does not hide another one`() {
        val request = AdbMessage(A_STLS, A_STLS_VERSION, 0)
        listening(request).use { one ->
            val tried = one.localPort
            assertNull(runBlocking { findWirelessPort(tried..tried, exclude = setOf(tried)) })
            // Close by, for the scan to knock on nobody else's ports.
            val near = (1..50).flatMap { listOf(tried - it, tried + it) }
            val other = near.firstNotNullOf { runCatching { listening(request, it) }.getOrNull() }
            other.use {
                val ports = minOf(tried, it.localPort)..maxOf(tried, it.localPort)
                assertEquals(it.localPort, runBlocking { findWirelessPort(ports, setOf(tried)) })
            }
        }
    }

    @Test
    fun `a port where nothing listens is passed over`() {
        // Held, so that no other program can listen there meanwhile.
        Socket().use { held ->
            held.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            assertNull(runBlocking { findWirelessPort(held.localPort..held.localPort) })
        }
    }
}
