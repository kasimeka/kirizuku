package moe.shizuku.manager.adb

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbStarterTest {

    // -- whether a port is really there -----------------------------------------------------------

    @Test
    fun `a port something is listening on is reported as listening`() = runBlocking {
        // A real socket, because that is the whole point of the check: the port number a start
        // reads out of `service.adb.tcp.port` says nothing on its own.
        ServerSocket(0).use { server ->
            assertTrue(AdbStarter.isPortListening(server.localPort))
        }
    }

    @Test
    fun `a port the daemon has left behind is not listening`() = runBlocking {
        // Issue #71: the number is still in the setting and nothing is behind it. Held, so that no other program can
        // listen there meanwhile.
        Socket().use { held ->
            held.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            assertFalse(AdbStarter.isPortListening(held.localPort))
        }
    }

    @Test
    fun `a port that is not a number at all is not listening`() = runBlocking {
        assertFalse(AdbStarter.isPortListening(0))
        assertFalse(AdbStarter.isPortListening(-1))
    }

    @Test
    fun `a retry connects again instead of reusing the failed attempt`() = runBlocking {
        var attempts = 0
        val connected =
            AdbStarter.connectWithRetry(maxAttempts = 2) {
                attempts++
                if (attempts == 1) throw SocketException("Connection reset") else attempts
            }

        assertEquals(2, attempts)
        assertEquals(2, connected)
    }

    @Test
    fun `a device that does not trust the key is not asked again`() = runBlocking {
        var attempts = 0
        val failure = runCatching {
            AdbStarter.connectWithRetry(maxAttempts = 2) {
                attempts++
                throw AdbPairingRequiredException("CERTIFICATE_UNKNOWN", null)
            }
        }

        assertEquals(1, attempts)
        assertTrue(failure.exceptionOrNull() is AdbPairingRequiredException)
    }
}
