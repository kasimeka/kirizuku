package moe.shizuku.manager.adb

import moe.shizuku.manager.adb.AdbProtocol.ADB_AUTH_TOKEN
import moe.shizuku.manager.adb.AdbProtocol.A_AUTH
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_STLS

/** adbd's auth challenge, which can only hold exactly [SIZE] bytes: the only thing kirizuku's key signs. */
internal class AuthToken private constructor(private val bytes: ByteArray) {

    fun copyBytes(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is AuthToken && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    companion object {
        /** adbd's TOKEN_SIZE, and the SHA-1 digest size its PKCS#1 signature expects. */
        const val SIZE = 20

        fun of(bytes: ByteArray): AuthToken? = if (bytes.size == SIZE) AuthToken(bytes.copyOf()) else null
    }
}

/** Which reply of the handshake the client is waiting for; each step moves to a later stage. */
internal enum class HandshakeStage {
    FIRST_REPLY,
    AFTER_TLS,
    AFTER_SIGNATURE,
    AFTER_PUBLIC_KEY,
}

internal enum class HandshakeRefusal {
    /** A port that claimed to be wireless debugging asked to sign a challenge, which a relay of adbd's would. */
    AUTH_ON_WIRELESS,

    /** A port that claimed to be wireless debugging connected without TLS, which a real one never does. */
    CNXN_ON_WIRELESS,

    /** The challenge was not adbd's 20 bytes. */
    BAD_TOKEN,

    /** A reply the handshake has no step for at this stage. */
    UNEXPECTED_REPLY,
}

internal sealed interface HandshakeStep {
    /** A step that sends something and waits for the reply at [next]. */
    sealed interface Continue : HandshakeStep {
        val next: HandshakeStage
    }

    data object StartTls : Continue {
        override val next = HandshakeStage.AFTER_TLS
    }

    data class Sign(val token: AuthToken) : Continue {
        override val next = HandshakeStage.AFTER_SIGNATURE
    }

    data object SendPublicKey : Continue {
        override val next = HandshakeStage.AFTER_PUBLIC_KEY
    }

    data object Connected : HandshakeStep

    data class Refused(val refusal: HandshakeRefusal) : HandshakeStep
}

internal fun handshakeStep(endpoint: AdbEndpoint, stage: HandshakeStage, reply: AdbMessage): HandshakeStep =
    when (stage) {
        HandshakeStage.FIRST_REPLY -> firstStep(endpoint, reply)
        HandshakeStage.AFTER_TLS,
        HandshakeStage.AFTER_PUBLIC_KEY -> connectedOrRefused(reply)
        // adbd did not know the key: it asks again, and is sent the public key for the user to accept.
        HandshakeStage.AFTER_SIGNATURE ->
            if (reply.isTokenRequest()) HandshakeStep.SendPublicKey else connectedOrRefused(reply)
    }

private fun firstStep(endpoint: AdbEndpoint, reply: AdbMessage): HandshakeStep =
    when (reply.command) {
        A_STLS -> HandshakeStep.StartTls
        A_AUTH ->
            when (endpoint) {
                is AdbEndpoint.WirelessDebugging -> HandshakeStep.Refused(HandshakeRefusal.AUTH_ON_WIRELESS)
                is AdbEndpoint.ClassicTcp -> signStep(reply)
            }
        A_CNXN ->
            when (endpoint) {
                is AdbEndpoint.WirelessDebugging -> HandshakeStep.Refused(HandshakeRefusal.CNXN_ON_WIRELESS)
                // An adbd without authentication, as on some debug builds.
                is AdbEndpoint.ClassicTcp -> HandshakeStep.Connected
            }
        else -> HandshakeStep.Refused(HandshakeRefusal.UNEXPECTED_REPLY)
    }

private fun signStep(reply: AdbMessage): HandshakeStep {
    if (!reply.isTokenRequest()) return HandshakeStep.Refused(HandshakeRefusal.UNEXPECTED_REPLY)
    val token = AuthToken.of(reply.data) ?: return HandshakeStep.Refused(HandshakeRefusal.BAD_TOKEN)
    return HandshakeStep.Sign(token)
}

private fun connectedOrRefused(reply: AdbMessage): HandshakeStep =
    if (reply.command == A_CNXN) HandshakeStep.Connected else HandshakeStep.Refused(HandshakeRefusal.UNEXPECTED_REPLY)

private fun AdbMessage.isTokenRequest(): Boolean = command == A_AUTH && arg0 == ADB_AUTH_TOKEN
