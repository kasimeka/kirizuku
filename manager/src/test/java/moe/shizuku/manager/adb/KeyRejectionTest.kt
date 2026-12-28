package moe.shizuku.manager.adb

import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyRejectionTest {
    @Test
    fun `an alert about the certificate is a rejection, however it is wrapped`() {
        val alert =
            SSLProtocolException(
                "Read error: ssl=0x7: Failure in SSL library, error:10000416:SSL routines:OPENSSL_internal:" +
                    "SSLV3_ALERT_CERTIFICATE_UNKNOWN"
            )
        assertTrue(alert.isKeyRejection())
        assertTrue(SSLHandshakeException("Handshake failed").apply { initCause(alert) }.isKeyRejection())
        assertTrue(IOException("tlsv1 alert access denied").isKeyRejection())
    }

    @Test
    fun `a handshake that was cut off is none`() {
        assertFalse(SSLHandshakeException("Connection closed by peer").isKeyRejection())
        assertFalse(SSLHandshakeException(null).apply { initCause(EOFException()) }.isKeyRejection())
        assertFalse(SocketException("Connection reset").isKeyRejection())
    }
}
