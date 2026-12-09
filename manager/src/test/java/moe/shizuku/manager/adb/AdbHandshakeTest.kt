package moe.shizuku.manager.adb

import moe.shizuku.manager.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import moe.shizuku.manager.adb.AdbProtocol.ADB_AUTH_TOKEN
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_OKAY
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.HandshakeRefusal.AUTH_ON_WIRELESS
import moe.shizuku.manager.adb.HandshakeRefusal.BAD_TOKEN
import moe.shizuku.manager.adb.HandshakeRefusal.CNXN_ON_WIRELESS
import moe.shizuku.manager.adb.HandshakeRefusal.UNEXPECTED_REPLY
import moe.shizuku.manager.adb.HandshakeStage.AFTER_PUBLIC_KEY
import moe.shizuku.manager.adb.HandshakeStage.AFTER_SIGNATURE
import moe.shizuku.manager.adb.HandshakeStage.AFTER_TLS
import moe.shizuku.manager.adb.HandshakeStage.FIRST_REPLY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the client does with each reply, by the kind of endpoint it believes it is talking to. The case this exists for:
 * a local app announces a fake wireless debugging service and relays adbd's challenge from the classic TCP port, hoping
 * kirizuku signs it with its key.
 */
class AdbHandshakeTest {

    private val wireless = AdbEndpoint.WirelessDebugging(port(37_727))
    private val classic = AdbEndpoint.ClassicTcp(port(5555))

    private val token = ByteArray(AuthToken.SIZE) { it.toByte() }

    @Test
    fun `the first reply decides the next step, for both kinds of endpoint`() {
        val sign = HandshakeStep.Sign(checkNotNull(AuthToken.of(token)))
        val table =
            listOf(
                Triple(wireless, frame(A_STLS), HandshakeStep.StartTls),
                Triple(classic, frame(A_STLS), HandshakeStep.StartTls),
                Triple(wireless, frame(A_AUTH, ADB_AUTH_TOKEN, token), refused(AUTH_ON_WIRELESS)),
                Triple(classic, frame(A_AUTH, ADB_AUTH_TOKEN, token), sign),
                Triple(wireless, frame(A_CNXN), refused(CNXN_ON_WIRELESS)),
                Triple(classic, frame(A_CNXN), HandshakeStep.Connected),
                Triple(wireless, frame(A_OKAY), refused(UNEXPECTED_REPLY)),
                Triple(classic, frame(A_OKAY), refused(UNEXPECTED_REPLY)),
                Triple(wireless, frame(A_AUTH, ADB_AUTH_SIGNATURE, token), refused(AUTH_ON_WIRELESS)),
                Triple(classic, frame(A_AUTH, ADB_AUTH_SIGNATURE, token), refused(UNEXPECTED_REPLY)),
            )
        table.forEach { (endpoint, reply, expected) ->
            assertEquals("$endpoint, command ${reply.command}", expected, handshakeStep(endpoint, FIRST_REPLY, reply))
        }
    }

    @Test
    fun `only a token of adbd's 20 bytes is signed`() {
        assertEquals(
            refused(BAD_TOKEN),
            handshakeStep(classic, FIRST_REPLY, frame(A_AUTH, ADB_AUTH_TOKEN, ByteArray(AuthToken.SIZE - 1))),
        )
        assertTrue(
            handshakeStep(classic, FIRST_REPLY, frame(A_AUTH, ADB_AUTH_TOKEN, ByteArray(AuthToken.SIZE)))
                is HandshakeStep.Sign
        )
        assertEquals(
            refused(BAD_TOKEN),
            handshakeStep(classic, FIRST_REPLY, frame(A_AUTH, ADB_AUTH_TOKEN, ByteArray(AuthToken.SIZE + 1))),
        )
        assertEquals(refused(BAD_TOKEN), handshakeStep(classic, FIRST_REPLY, frame(A_AUTH, ADB_AUTH_TOKEN)))
    }

    @Test
    fun `a token can only be built from exactly 20 bytes`() {
        assertNull(AuthToken.of(ByteArray(19)))
        assertNotNull(AuthToken.of(ByteArray(20)))
        assertNull(AuthToken.of(ByteArray(21)))
    }

    @Test
    fun `a token keeps its own copy of the bytes it was built from`() {
        val bytes = token.copyOf()
        val built = checkNotNull(AuthToken.of(bytes))
        bytes.fill(0)
        assertTrue(built.copyBytes().contentEquals(token))
    }

    @Test
    fun `the replies after the first`() {
        val table =
            listOf(
                Triple(AFTER_TLS, frame(A_CNXN), HandshakeStep.Connected),
                Triple(AFTER_TLS, frame(A_AUTH, ADB_AUTH_TOKEN, token), refused(UNEXPECTED_REPLY)),
                Triple(AFTER_TLS, frame(A_STLS), refused(UNEXPECTED_REPLY)),
                Triple(AFTER_SIGNATURE, frame(A_CNXN), HandshakeStep.Connected),
                Triple(AFTER_SIGNATURE, frame(A_AUTH, ADB_AUTH_TOKEN, token), HandshakeStep.SendPublicKey),
                Triple(AFTER_SIGNATURE, frame(A_STLS), refused(UNEXPECTED_REPLY)),
                Triple(AFTER_PUBLIC_KEY, frame(A_CNXN), HandshakeStep.Connected),
                Triple(AFTER_PUBLIC_KEY, frame(A_AUTH, ADB_AUTH_TOKEN, token), refused(UNEXPECTED_REPLY)),
            )
        listOf(wireless, classic).forEach { endpoint ->
            table.forEach { (stage, reply, expected) ->
                assertEquals("$stage, command ${reply.command}", expected, handshakeStep(endpoint, stage, reply))
            }
        }
    }

    @Test
    fun `every step that continues moves to a later stage, so a handshake ends`() {
        val steps =
            listOf(
                HandshakeStep.StartTls,
                HandshakeStep.Sign(checkNotNull(AuthToken.of(token))),
                HandshakeStep.SendPublicKey,
            )
        val reachedFrom =
            mapOf(
                HandshakeStep.StartTls to FIRST_REPLY,
                steps[1] to FIRST_REPLY,
                HandshakeStep.SendPublicKey to AFTER_SIGNATURE,
            )
        steps.forEach { step -> assertTrue("$step", step.next > reachedFrom.getValue(step)) }
    }

    @Test
    fun `a port is 1 to 65535`() {
        listOf(-1, 0, 65_536).forEach { assertNull("$it", Port.of(it)) }
        listOf(1, 5555, 65_535).forEach { assertEquals(it, Port.of(it)?.value) }
    }

    private fun port(value: Int) = checkNotNull(Port.of(value))

    private fun frame(command: Int, arg0: Int = 0, data: ByteArray = ByteArray(0)) = AdbMessage(command, arg0, 0, data)

    private fun refused(refusal: HandshakeRefusal) = HandshakeStep.Refused(refusal)
}
