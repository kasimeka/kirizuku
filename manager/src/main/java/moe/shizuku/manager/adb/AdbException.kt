package moe.shizuku.manager.adb

import java.io.IOException

open class AdbException(cause: Throwable? = null) : Exception(cause)

/**
 * The endpoint answered the handshake in a way its kind never does: failed like a closed port, so a search moves on.
 */
internal class AdbEndpointRefusedException(val endpoint: AdbEndpoint, val refusal: HandshakeRefusal) :
    IOException("refused port ${endpoint.port.value}: $refusal")

class AdbInvalidPairingCodeException : AdbException()

class AdbKeyException(cause: Throwable) : AdbException(cause)
